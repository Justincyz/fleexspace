package com.fleexspace.integration.adapters.tiktok;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * TikTok Shop 适配器（D0017 B2 序列第二位，Justin 2026-12-15 排期
 * Shopify → TikTok → eBay → Amazon → Walmart → Temu → Shopline）：
 * OAuth 按店授权（service_id 授权链接、code 换令牌、refresh 轮换）、
 * 每请求 HMAC-SHA256 签名 + shop_cipher、订单搜索水位拉取进池、
 * 库存绝对量回写、包裹发货确认、webhook 验签。
 *
 * <p><b>证据等级明示</b>：TikTok 官方文档本轮未取回（调研 route1 §2），
 * 以下接口名/字段/签名算法/状态名全部为第三方转述、<b>未核实（官方）</b>，
 * 应用申请 Justin 已搁置（2026-12-15「都先放着」）。凭证经环境变量
 * 注入，未配置明示拒绝；替身测试回放转述形态载荷，不冒充已联通。
 * Partner Center 注册后须登录态逐项复核：授权 host 与 token 有效期、
 * 签名串构成、订单/库存/履约接口名与字段、ON_HOLD 地址口径、
 * webhook 事件名与重试、限流数值、跨境店 vs 本地店差异。</p>
 *
 * <p>登记店铺约定：shopCode = TikTok shop id；shop_cipher 不落库，
 * 每次业务调用先经授权店铺列表按 id 解析（无状态、免迁移；
 * 联通后如限流吃紧再加缓存，登记待办）。</p>
 */
@Component
@ConditionalOnProperty(name = "fleex.platform.tiktok-shop.enabled", havingValue = "true",
        matchIfMissing = true)
public class TikTokShopPlatformAdapter implements PlatformCanonical.PlatformAdapter {

    public static final String PLATFORM_CODE = "tiktok_shop";

    private final TikTokTransport transport;
    private final String appKey;
    private final String appSecret;
    private final String serviceId;
    private final String authorizeHost;
    private final String authHost;
    private final String apiHost;
    private final ObjectMapper mapper = new ObjectMapper();

    public TikTokShopPlatformAdapter(TikTokTransport transport,
                                     @Value("${fleex.platform.tiktok-shop.app-key:}") String appKey,
                                     @Value("${fleex.platform.tiktok-shop.app-secret:}") String appSecret,
                                     @Value("${fleex.platform.tiktok-shop.service-id:}") String serviceId,
                                     @Value("${fleex.platform.tiktok-shop.authorize-host:https://services.tiktokshop.com}") String authorizeHost,
                                     @Value("${fleex.platform.tiktok-shop.auth-host:https://auth.tiktok-shops.com}") String authHost,
                                     @Value("${fleex.platform.tiktok-shop.api-host:https://open-api.tiktokglobalshop.com}") String apiHost) {
        this.transport = transport;
        this.appKey = appKey;
        this.appSecret = appSecret;
        this.serviceId = serviceId;
        this.authorizeHost = authorizeHost;
        this.authHost = authHost;
        this.apiHost = apiHost;
    }

    @Override
    public String platformCode() {
        return PLATFORM_CODE;
    }

    @Override
    public IntegrationCanonical.CapabilityMatrix capabilities() {
        return PlatformCanonical.platformChannel();
    }

    @Override
    public String buildAuthorizeUrl(PlatformCanonical.ShopRef shop, String state) {
        requireConfigured();
        return authorizeHost + "/open/authorize"
                + "?service_id=" + enc(serviceId)
                + "&state=" + enc(state);
    }

    @Override
    public PlatformCanonical.OAuthTokens exchangeCode(PlatformCanonical.ShopRef shop, String code) {
        requireConfigured();
        return tokenRequest("/api/v2/token/get", Map.of(
                "auth_code", code, "grant_type", "authorized_code"));
    }

    @Override
    public PlatformCanonical.OAuthTokens refreshTokens(PlatformCanonical.ShopRef shop,
                                                       String refreshToken) {
        requireConfigured();
        return tokenRequest("/api/v2/token/refresh", Map.of(
                "refresh_token", refreshToken, "grant_type", "refresh_token"));
    }

    private PlatformCanonical.OAuthTokens tokenRequest(String path, Map<String, String> extra) {
        Map<String, String> params = new TreeMap<>();
        params.put("app_key", appKey);
        params.put("app_secret", appSecret);
        params.putAll(extra);
        String response = transport.request("GET", authHost + path + "?" + query(params),
                Map.of(), null);
        JsonNode data = dataNode(response, "令牌");
        String access = text(data, "access_token");
        if (access == null) {
            throw new TikTokTransport.TikTokApiException(
                    "TikTok Shop 令牌响应缺 access_token: " + truncate(response));
        }
        List<String> scopes = new ArrayList<>();
        for (JsonNode scope : data.path("granted_scopes")) {
            scopes.add(scope.asText());
        }
        return new PlatformCanonical.OAuthTokens(access, text(data, "refresh_token"),
                epoch(data, "access_token_expire_in"), epoch(data, "refresh_token_expire_in"),
                scopes.isEmpty() ? null : String.join(",", scopes));
    }

    /**
     * webhook 验签（第三方转述，未核实）：Authorization 头 =
     * HMAC-SHA256(app_key + rawBody, app_secret) hex，常量时间比较。
     */
    @Override
    public boolean verifyWebhook(String shopCode, String topic, String signature, String rawBody) {
        if (appKey == null || appKey.isBlank() || appSecret == null || appSecret.isBlank()
                || signature == null) {
            return false;
        }
        String expected = hmacHex(appSecret, appKey + (rawBody == null ? "" : rawBody));
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    /** 信封在载荷体（type/shop_id）与 Authorization 头，不在标准头组。 */
    @Override
    public PlatformCanonical.WebhookEnvelope parseWebhookEnvelope(Map<String, String> headers,
                                                                  String rawBody) {
        String signature = null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase("authorization")) {
                signature = e.getValue();
            }
        }
        try {
            JsonNode root = mapper.readTree(rawBody == null ? "{}" : rawBody);
            return new PlatformCanonical.WebhookEnvelope(
                    text(root, "shop_id"), text(root, "type"), null, signature);
        } catch (Exception e) {
            return new PlatformCanonical.WebhookEnvelope(null, null, null, signature);
        }
    }

    @Override
    public boolean isDeauthorizationEvent(String topic) {
        // 事件名未核实（官方）：解绑事件名待 Partner Center 复核后对齐
        return "SELLER_DEAUTHORIZATION".equals(topic) || "DEAUTHORIZATION".equals(topic);
    }

    /**
     * 订单状态事件只带 order_id/status（转述），不带明细与地址：
     * 不伪造订单进池，返回 null 走 IGNORED_TOPIC + inbox 留痕，
     * 订单本体由拉单对账补齐。若载荷带完整订单（line_items），
     * 按标准订单解析进池。
     */
    @Override
    public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic, String rawBody) {
        if (topic == null || !topic.contains("ORDER")) {
            return null;
        }
        try {
            JsonNode data = mapper.readTree(rawBody).path("data");
            if (!data.path("line_items").isArray() || data.path("line_items").isEmpty()) {
                return null;
            }
            return parseOrder(data);
        } catch (TikTokTransport.TikTokApiException e) {
            throw e;
        } catch (Exception e) {
            throw new TikTokTransport.TikTokApiException(
                    "TikTok Shop webhook 订单解析失败: " + e.getMessage());
        }
    }

    @Override
    public PlatformCanonical.OrderPullPage pullOrders(PlatformCanonical.ShopRef shop,
                                                      String accessToken, Instant sinceWatermark,
                                                      String cursor) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (sinceWatermark != null) {
            body.put("update_time_ge", sinceWatermark.getEpochSecond());
        }
        body.put("page_size", 100);
        if (cursor != null && !cursor.isBlank()) {
            body.put("page_token", cursor);
        }
        JsonNode data = signedRequest("POST", "/order/202309/orders/search",
                shop, accessToken, body);
        // 深挖二十一轮信封 fail-closed：data/orders 缺失不得空页假成功
        if (!data.isObject() || !data.path("orders").isArray()) {
            throw new TikTokTransport.TikTokApiException(
                    "TikTok Shop 拉单响应缺 data/orders 容器，拒绝假成功空页: "
                            + truncate(data.toString()));
        }
        List<PlatformCanonical.PlatformOrderRecord> records = new ArrayList<>();
        Instant watermark = sinceWatermark;
        for (JsonNode node : data.path("orders")) {
            PlatformCanonical.PlatformOrderRecord record = parseOrder(node);
            records.add(record);
            if (record.platformUpdatedAt() != null
                    && (watermark == null || record.platformUpdatedAt().isAfter(watermark))) {
                watermark = record.platformUpdatedAt();
            }
        }
        String next = text(data, "next_page_token");
        return new PlatformCanonical.OrderPullPage(records,
                next == null || next.isBlank() ? null : next, watermark);
    }

    /**
     * 库存绝对量回写。映射约定（登记）：platformInventoryItemId 承载
     * "productId/skuId"（TikTok 库存接口按 product+sku 定位，seller_sku
     * 只是 join key）；缺失或格式不对明示拒绝，不猜。
     */
    @Override
    public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                         PlatformCanonical.InventoryLevelCommand command) {
        String ref = command.platformInventoryItemId();
        if (ref == null || !ref.contains("/")) {
            throw new TikTokTransport.TikTokApiException(
                    "库存回写缺 productId/skuId 映射（SKU " + command.platformSku()
                            + "，platformInventoryItemId 须为 productId/skuId）");
        }
        String productId = ref.substring(0, ref.indexOf('/'));
        String skuId = ref.substring(ref.indexOf('/') + 1);
        Map<String, Object> inventory = new LinkedHashMap<>();
        inventory.put("quantity", command.absoluteQty());
        if (command.platformLocationId() != null) {
            inventory.put("warehouse_id", command.platformLocationId());
        }
        Map<String, Object> sku = new LinkedHashMap<>();
        sku.put("id", skuId);
        sku.put("inventory", List.of(inventory));
        signedRequest("PUT", "/product/202309/products/" + productId + "/inventory/update",
                shop, accessToken, Map.of("skus", List.of(sku)));
    }

    /**
     * 发货确认：包裹 ship 回传 tracking（面单购买与发货确认拆分，
     * 本接口只回传 tracking）。platformFulfillmentRef = 包裹 id，
     * carrierName 承载 shipping_provider_id（承运商映射登记待办）。
     */
    @Override
    public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                PlatformCanonical.ShipmentConfirmation confirmation) {
        if (confirmation.platformFulfillmentRef() == null
                || confirmation.platformFulfillmentRef().isBlank()) {
            throw new TikTokTransport.TikTokApiException(
                    "发货确认缺包裹 id（platformFulfillmentRef，订单 "
                            + confirmation.platformOrderId() + "）");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tracking_number", confirmation.trackingNo());
        if (confirmation.carrierName() != null) {
            body.put("shipping_provider_id", confirmation.carrierName());
        }
        signedRequest("POST",
                "/fulfillment/202309/packages/" + confirmation.platformFulfillmentRef() + "/ship",
                shop, accessToken, body);
    }

    // ------------------------------------------------------------ 签名与调用

    /**
     * 每请求签名（第三方转述，未核实）：plain = secret + path +
     * 参数按 key 升序 k+v 拼接（sign/access_token 不入签）+ body + secret，
     * HMAC-SHA256 hex。
     */
    static String sign(String secret, String path, Map<String, String> params, String body) {
        StringBuilder plain = new StringBuilder(secret).append(path);
        new TreeMap<>(params).forEach((k, v) -> {
            if (!"sign".equals(k) && !"access_token".equals(k)) {
                plain.append(k).append(v);
            }
        });
        if (body != null) {
            plain.append(body);
        }
        plain.append(secret);
        return hmacHex(secret, plain.toString());
    }

    private JsonNode signedRequest(String method, String path, PlatformCanonical.ShopRef shop,
                                   String accessToken, Map<String, Object> body) {
        requireConfigured();
        String cipher = resolveShopCipher(shop, accessToken);
        String json = body == null ? null : writeJson(body);
        Map<String, String> params = new TreeMap<>();
        params.put("app_key", appKey);
        params.put("timestamp", String.valueOf(Instant.now().getEpochSecond()));
        params.put("shop_cipher", cipher);
        params.put("sign", sign(appSecret, path, params, json));
        String response = transport.request(method, apiHost + path + "?" + query(params),
                Map.of("x-tts-access-token", accessToken), json);
        return dataNode(response, path);
    }

    /** shop_cipher 解析：授权店铺列表按 shop id 匹配登记店铺，不落库。 */
    private String resolveShopCipher(PlatformCanonical.ShopRef shop, String accessToken) {
        String path = "/authorization/202309/shops";
        Map<String, String> params = new TreeMap<>();
        params.put("app_key", appKey);
        params.put("timestamp", String.valueOf(Instant.now().getEpochSecond()));
        params.put("sign", sign(appSecret, path, params, null));
        String response = transport.request("GET", apiHost + path + "?" + query(params),
                Map.of("x-tts-access-token", accessToken), null);
        JsonNode data = dataNode(response, path);
        for (JsonNode node : data.path("shops")) {
            if (shop.shopCode() != null && shop.shopCode().equals(text(node, "id"))) {
                String cipher = text(node, "cipher");
                if (cipher != null) {
                    return cipher;
                }
            }
        }
        throw new TikTokTransport.TikTokApiException(
                "授权店铺列表未找到登记店铺 " + shop.shopCode()
                        + "（shop_cipher 解析失败，核对登记 shop id 与授权范围）");
    }

    private JsonNode dataNode(String response, String action) {
        try {
            JsonNode root = mapper.readTree(response);
            int code = root.path("code").asInt(-1);
            if (code != 0) {
                throw new TikTokTransport.TikTokApiException("TikTok Shop " + action
                        + " 业务错误 code=" + code + " message="
                        + text(root, "message") + "，响应: " + truncate(response));
            }
            return root.path("data");
        } catch (TikTokTransport.TikTokApiException e) {
            throw e;
        } catch (Exception e) {
            throw new TikTokTransport.TikTokApiException(
                    "TikTok Shop " + action + " 响应解析失败: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 解析

    private PlatformCanonical.PlatformOrderRecord parseOrder(JsonNode node) {
        String status = text(node, "status");
        // 状态口径（转述，未核实）：AWAITING_SHIPMENT/PARTIALLY_SHIPPING
        // 可履约；ON_HOLD 反悔期地址不返回，硬排除不进池，解除后拉单补齐；
        // 其余（已发货/取消/完成）不进池。rawStatus 原样留痕。
        boolean fulfillable = "AWAITING_SHIPMENT".equals(status)
                || "PARTIALLY_SHIPPING".equals(status);
        boolean cancelled = status != null && status.toUpperCase().contains("CANCEL");
        if (cancelled) {
            fulfillable = false;
        }
        String excludeReason = fulfillable ? null
                : cancelled ? "订单已取消，硬排除不进池"
                        : "ON_HOLD".equals(status)
                                ? "ON_HOLD 反悔期（地址不返回），硬排除不进池，解除后拉单补齐"
                                : "状态 " + status + " 非待发货，硬排除不进池";
        // line_items 一件一行：同 seller_sku 聚合数量（单价取首行）
        Map<String, PlatformCanonical.PlatformOrderLine> bySku = new LinkedHashMap<>();
        for (JsonNode li : node.path("line_items")) {
            String sku = text(li, "seller_sku");
            PlatformCanonical.PlatformOrderLine prev = bySku.get(sku);
            bySku.put(sku, new PlatformCanonical.PlatformOrderLine(
                    text(li, "id"), sku, (prev == null ? 0 : prev.qty()) + 1,
                    text(li, "product_name"), decimal(li, "sale_price")));
        }
        JsonNode addr = node.path("recipient_address");
        JsonNode payment = node.path("payment");
        return new PlatformCanonical.PlatformOrderRecord(
                text(node, "id"), text(node, "id"), status,
                fulfillable, cancelled, excludeReason,
                text(node, "warehouse_id"), null,
                text(addr, "name"), text(addr, "region_code"), text(addr, "state"),
                text(addr, "city"), text(addr, "full_address"), text(addr, "postal_code"),
                decimal(payment, "total_amount"), text(payment, "currency"),
                epoch(node, "create_time"), epoch(node, "update_time"),
                List.copyOf(bySku.values()), Map.of());
    }

    private void requireConfigured() {
        if (appKey == null || appKey.isBlank() || appSecret == null || appSecret.isBlank()
                || serviceId == null || serviceId.isBlank()) {
            throw new PlatformCanonical.PlatformNotConfiguredException(
                    "TikTok Shop 应用凭证未配置（FLEEX_TIKTOK_APP_KEY/APP_SECRET/SERVICE_ID），"
                            + "完成 Partner Center 申请后注入，申请搁置期不冒充已联通");
        }
    }

    private String writeJson(Object body) {
        try {
            return mapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new TikTokTransport.TikTokApiException("请求构造失败: " + e.getMessage());
        }
    }

    private static String query(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        params.forEach((k, v) -> {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(enc(k)).append('=').append(enc(v));
        });
        return sb.toString();
    }

    private static String hmacHex(String secret, String plain) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new TikTokTransport.TikTokApiException("签名计算失败: " + e.getMessage());
        }
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    private static BigDecimal decimal(JsonNode node, String field) {
        String v = text(node, field);
        return v == null ? null : new BigDecimal(v);
    }

    private static Instant epoch(JsonNode node, String field) {
        long v = node.path(field).asLong(0);
        return v > 0 ? Instant.ofEpochSecond(v) : null;
    }

    private static String truncate(String s) {
        return s == null ? "" : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
