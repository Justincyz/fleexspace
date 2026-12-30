package com.fleexspace.integration.adapters.shopline;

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
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shopline 适配器（D0017 B2 序列第七位、收官，Justin 2026-12-15
 * 排期 Shopify → TikTok → eBay → Amazon → Walmart → Temu →
 * Shopline）：OAuth authorization code grant 按店授权、private
 * app token 录入、订单 REST 水位拉取进池、库存绝对量回写、
 * fulfillment 发货确认回传 tracking、webhook HMAC 验签。
 *
 * <p><b>证据等级明示</b>（调研 route1 §7，2026-12-14 官方实证）：
 * public/custom app 走 OAuth 2.0 authorization code grant，商家
 * 批准 scope（如 {@code read_orders}）→ code（10 分钟）→
 * <b>签名请求</b>换 access token（<b>10 小时</b>，需提前 refresh），
 * app key/secret 在 Partner Portal；private app token 在店铺后台
 * 取得、有效期 3 年；custom app 须配 IP allowlist（≤100 个出口
 * IP），不匹配则调用/token 失败；Admin REST/GraphQL 拉订单；
 * webhook 推送（{@code orders/update} 等 topic，
 * {@code X-Shopline-Hmac-Sha256} 验签、5 秒内响应、48 小时内
 * 最多重试 19 次、可能重复投递、官方建议配合对账）；库存
 * {@code write_inventory} scope 修改多 location 库存，订单库存
 * 扣减策略可由 {@code inventory_behaviour} 控制；fulfillment
 * order 模型，按 fulfillment order 或按订单创建 fulfillment
 * 发货，Update tracking information 回传 tracking、可选通知
 * 客户；REST Admin API 每 app×每店 leaky bucket 4 QPS、burst
 * 40；public app 上架审核官方承诺 7 个工作日（含 GDPR webhook、
 * IP allowlist、OAuth 合规）；development store 测试。
 * <b>未核实</b>：库存回写确切接口名/批量方式、GraphQL 限流
 * 数值、开发者费用/分成、dev store 开通条件、与旧版 open-api
 * 平台迁移关系；以及本包实现所据的接口路径/参数名/字段形态/
 * 换 token 签名算法/webhook 验签编码/解绑事件名——官方页未
 * 打开核实，按 Shopify 同构形态实现并逐项标注，Partner Portal
 * 注册 + development store 联通后逐项对齐。凭证经环境变量
 * 注入，未配置明示拒绝；替身测试回放同构形态载荷，
 * <b>未接真实店铺、不冒充已联通</b>。</p>
 *
 * <p>登记店铺约定：shopCode = 店铺域名（如
 * {@code demo.myshopline.com}，域名形态未核实）；库存映射约定：
 * platformInventoryItemId/platformLocationId 承载平台库存项/
 * location 标识；发货确认 platformFulfillmentRef 承载 location
 * 标识（可空）。已履约/已取消单硬排除不进池。</p>
 */
@Component
@ConditionalOnProperty(name = "fleex.platform.shopline.enabled",
        havingValue = "true", matchIfMissing = true)
public class ShoplinePlatformAdapter implements PlatformCanonical.PlatformAdapter {

    public static final String PLATFORM_CODE = "shopline";

    /** access token 有效期 10 小时（官方实证，响应缺 expires_in 时落此口径）。 */
    static final long TOKEN_TTL_SECONDS = 10 * 3600L;

    private final ShoplineTransport transport;
    private final String appKey;
    private final String appSecret;
    private final String redirectUri;
    private final String scopes;
    private final String apiVersion;
    private final ObjectMapper mapper = new ObjectMapper();

    public ShoplinePlatformAdapter(ShoplineTransport transport,
                                   @Value("${fleex.platform.shopline.app-key:}") String appKey,
                                   @Value("${fleex.platform.shopline.app-secret:}") String appSecret,
                                   @Value("${fleex.platform.shopline.redirect-uri:}") String redirectUri,
                                   @Value("${fleex.platform.shopline.scopes:read_orders,write_orders,read_inventory,write_inventory}") String scopes,
                                   @Value("${fleex.platform.shopline.api-version:v20240601}") String apiVersion) {
        this.transport = transport;
        this.appKey = appKey;
        this.appSecret = appSecret;
        this.redirectUri = redirectUri;
        this.scopes = scopes;
        this.apiVersion = apiVersion;
    }

    @Override
    public String platformCode() {
        return PLATFORM_CODE;
    }

    @Override
    public IntegrationCanonical.CapabilityMatrix capabilities() {
        return PlatformCanonical.platformChannel();
    }

    /**
     * 授权跳转（OAuth code grant 官方实证；授权路径与参数名未
     * 核实，按 Shopify 同构形态）：商家批准 scope 后回调 code
     *（10 分钟有效）。
     */
    @Override
    public String buildAuthorizeUrl(PlatformCanonical.ShopRef shop, String state) {
        requireConfigured();
        return "https://" + shop.shopCode() + "/admin/oauth/authorize"
                + "?app_key=" + enc(appKey)
                + "&scope=" + enc(scopes)
                + "&redirect_uri=" + enc(redirectUri)
                + "&state=" + enc(state);
    }

    /** code 换 token：签名请求（机制官方实证，签名算法未核实）。 */
    @Override
    public PlatformCanonical.OAuthTokens exchangeCode(PlatformCanonical.ShopRef shop,
                                                      String code) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("app_key", appKey);
        body.put("code", code);
        body.put("grant_type", "authorization_code");
        return tokenRequest(shop, body);
    }

    /** refresh（token 10 小时需提前 refresh，官方实证；形态未核实）。 */
    @Override
    public PlatformCanonical.OAuthTokens refreshTokens(PlatformCanonical.ShopRef shop,
                                                       String refreshToken) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("app_key", appKey);
        body.put("grant_type", "refresh_token");
        body.put("refresh_token", refreshToken);
        PlatformCanonical.OAuthTokens tokens = tokenRequest(shop, body);
        // refresh 响应未回新 refresh token 时保留原值，不伪造轮换
        return tokens.refreshToken() != null ? tokens
                : new PlatformCanonical.OAuthTokens(tokens.accessToken(), refreshToken,
                        tokens.accessExpiresAt(), tokens.refreshExpiresAt(),
                        tokens.scopes());
    }

    private PlatformCanonical.OAuthTokens tokenRequest(PlatformCanonical.ShopRef shop,
                                                       Map<String, Object> body) {
        requireConfigured();
        String json = writeJson(body);
        String response = transport.request("POST",
                "https://" + shop.shopCode() + "/admin/oauth/token",
                Map.of("X-Shopline-Sign", sign(json)), json);
        try {
            JsonNode root = mapper.readTree(response);
            String access = text(root, "access_token");
            if (access == null) {
                throw new ShoplineTransport.ShoplineApiException(
                        "Shopline 令牌响应缺 access_token: " + truncate(response));
            }
            long expiresIn = root.path("expires_in").asLong(0);
            return new PlatformCanonical.OAuthTokens(access,
                    text(root, "refresh_token"),
                    Instant.now().plusSeconds(
                            expiresIn > 0 ? expiresIn : TOKEN_TTL_SECONDS),
                    null, text(root, "scope"));
        } catch (ShoplineTransport.ShoplineApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ShoplineTransport.ShoplineApiException(
                    "Shopline 令牌响应解析失败: " + e.getMessage());
        }
    }

    /**
     * 换 token 请求签名（机制官方实证，算法未核实）：占位口径
     * HMAC-SHA256(appSecret, 请求体) hex，app secret 不入请求体；
     * 联通后按官方口径对齐。
     */
    private String sign(String jsonBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(appSecret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            return HexFormat.of().formatHex(
                    mac.doFinal(jsonBody.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new ShoplineTransport.ShoplineApiException(
                    "签名计算失败: " + e.getMessage());
        }
    }

    /**
     * private app token 接入（官方实证：店铺后台取得、有效期
     * 3 年）：客户交付 token 后录入校验——以 token 回读店铺档案
     * 并核对域名与登记一致（防串店）；回读接口路径/字段未核实，
     * 按 Shopify 同构形态。
     */
    @Override
    public boolean supportsCustomToken() {
        return true;
    }

    @Override
    public PlatformCanonical.ShopProfile verifyCustomToken(PlatformCanonical.ShopRef shop,
                                                           String accessToken) {
        String response = transport.request("GET",
                apiBase(shop) + "/shop.json",
                Map.of("Authorization", "Bearer " + accessToken), null);
        try {
            JsonNode shopNode = mapper.readTree(response).path("shop");
            String domain = text(shopNode, "domain");
            if (domain == null) {
                domain = text(shopNode, "myshopify_domain");
            }
            if (domain != null && !domain.equalsIgnoreCase(shop.shopCode())) {
                throw new ShoplineTransport.ShoplineApiException(
                        "private app token 所属店铺与登记不一致: token 店铺="
                                + domain + "，登记店铺=" + shop.shopCode());
            }
            return new PlatformCanonical.ShopProfile(
                    domain == null ? shop.shopCode() : domain,
                    text(shopNode, "name"), text(shopNode, "currency"), null);
        } catch (ShoplineTransport.ShoplineApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ShoplineTransport.ShoplineApiException(
                    "Shopline 店铺回读解析失败: " + e.getMessage());
        }
    }

    /**
     * webhook 验签：X-Shopline-Hmac-Sha256（头名官方实证，编码
     * 未核实）——base64 与 hex 两种形态都接受、常量时间比对，
     * 联通后按官方口径收敛；无 secret fail-closed。
     */
    @Override
    public boolean verifyWebhook(String shopCode, String topic, String signature,
                                 String rawBody) {
        return verifyWithSecret(appSecret, signature, rawBody);
    }

    /** private/custom app webhook 以随店 secret 验签（同口径）。 */
    @Override
    public boolean verifyWebhookWithSecret(String secret, String shopCode,
                                           String topic, String signature,
                                           String rawBody) {
        return verifyWithSecret(secret, signature, rawBody);
    }

    private boolean verifyWithSecret(String secret, String signature,
                                     String rawBody) {
        if (secret == null || secret.isBlank() || signature == null) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            byte[] digest = mac.doFinal(
                    (rawBody == null ? "" : rawBody).getBytes(StandardCharsets.UTF_8));
            String given = signature.trim();
            return MessageDigest.isEqual(
                    Base64.getEncoder().encodeToString(digest)
                            .getBytes(StandardCharsets.UTF_8),
                    given.getBytes(StandardCharsets.UTF_8))
                    || MessageDigest.isEqual(
                            HexFormat.of().formatHex(digest)
                                    .getBytes(StandardCharsets.UTF_8),
                            given.toLowerCase().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean isDeauthorizationEvent(String topic) {
        // GDPR webhook 存在为官方实证，解绑/卸载事件名未核实：
        // 不臆造主题名，恒 false；商家卸载后业务调用失败的既有
        // 异常路径承接，事件名复核后补（同 Temu 口径）
        return false;
    }

    /** 订单类 webhook 载荷（REST 形态订单对象）→ 标准订单。 */
    @Override
    public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic,
                                                                   String rawBody) {
        if (topic == null || !topic.startsWith("orders/")) {
            return null;
        }
        try {
            return parseOrder(mapper.readTree(rawBody));
        } catch (Exception e) {
            throw new ShoplineTransport.ShoplineApiException(
                    "Shopline webhook 订单解析失败: " + e.getMessage());
        }
    }

    /**
     * 订单 REST 水位拉取（Admin REST 拉订单官方实证；路径/参数/
     * 字段形态未核实，按 Shopify 同构）：updated_at_min 水位 +
     * page 游标（cursor 承载页号），一页 50 条；已履约/已取消
     * 硬排除，rawStatus 原样留痕。REST 限流 4 QPS/店（官方
     * 实证）由通用层限流背压承接，本适配器不自限速。
     */
    @Override
    public PlatformCanonical.OrderPullPage pullOrders(PlatformCanonical.ShopRef shop,
                                                      String accessToken,
                                                      Instant sinceWatermark,
                                                      String cursor) {
        int page = 1;
        if (cursor != null && !cursor.isBlank()) {
            try {
                page = Integer.parseInt(cursor.trim());
            } catch (NumberFormatException e) {
                throw new ShoplineTransport.ShoplineApiException(
                        "Shopline 拉单游标须为页号: " + cursor);
            }
        }
        String url = apiBase(shop) + "/orders.json?limit=50&page=" + page
                + (sinceWatermark == null ? ""
                        : "&updated_at_min=" + enc(sinceWatermark.toString()));
        String response = transport.request("GET", url,
                Map.of("Authorization", "Bearer " + accessToken), null);
        try {
            JsonNode orders = mapper.readTree(response).path("orders");
            // 深挖二十一轮信封 fail-closed：orders 缺失不得空页假成功
            if (!orders.isArray()) {
                throw new ShoplineTransport.ShoplineApiException(
                        "Shopline 拉单响应缺 orders 容器，拒绝假成功空页: "
                                + truncate(response));
            }
            List<PlatformCanonical.PlatformOrderRecord> records = new ArrayList<>();
            Instant watermark = sinceWatermark;
            for (JsonNode node : orders) {
                PlatformCanonical.PlatformOrderRecord record = parseOrder(node);
                records.add(record);
                if (record.platformUpdatedAt() != null
                        && (watermark == null
                                || record.platformUpdatedAt().isAfter(watermark))) {
                    watermark = record.platformUpdatedAt();
                }
            }
            return new PlatformCanonical.OrderPullPage(records,
                    records.size() == 50 ? String.valueOf(page + 1) : null,
                    watermark);
        } catch (ShoplineTransport.ShoplineApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ShoplineTransport.ShoplineApiException(
                    "Shopline 拉单响应解析失败: " + e.getMessage());
        }
    }

    /**
     * 库存绝对量回写（write_inventory scope 修改多 location 库存
     * 官方实证；确切接口名/批量方式未核实，按 Shopify 同构形态）：
     * 缺 inventoryItemId/locationId 映射明示拒绝，不猜。
     */
    @Override
    public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                         PlatformCanonical.InventoryLevelCommand command) {
        if (command.platformInventoryItemId() == null
                || command.platformLocationId() == null) {
            throw new ShoplineTransport.ShoplineApiException(
                    "库存回写缺 inventoryItemId/locationId 映射（SKU "
                            + command.platformSku() + "）");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("location_id", command.platformLocationId());
        body.put("inventory_item_id", command.platformInventoryItemId());
        body.put("available", command.absoluteQty());
        assertNoWriteError(transport.request("POST",
                apiBase(shop) + "/inventory_levels/set.json",
                Map.of("Authorization", "Bearer " + accessToken), writeJson(body)),
                "库存回写");
    }

    /**
     * 发货确认（fulfillment order 模型 + tracking 回传官方实证；
     * 接口路径/字段未核实，按 Shopify 同构形态）：按订单创建
     * fulfillment，platformFulfillmentRef 承载 location 标识
     *（可空），可选通知客户。
     */
    @Override
    public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                PlatformCanonical.ShipmentConfirmation confirmation) {
        Map<String, Object> fulfillment = new LinkedHashMap<>();
        if (confirmation.platformFulfillmentRef() != null
                && !confirmation.platformFulfillmentRef().isBlank()) {
            fulfillment.put("location_id", confirmation.platformFulfillmentRef());
        }
        fulfillment.put("tracking_number", confirmation.trackingNo());
        if (confirmation.carrierName() != null) {
            fulfillment.put("tracking_company", confirmation.carrierName());
        }
        fulfillment.put("notify_customer", confirmation.notifyCustomer());
        assertNoWriteError(transport.request("POST",
                apiBase(shop) + "/orders/" + confirmation.platformOrderId()
                        + "/fulfillments.json",
                Map.of("Authorization", "Bearer " + accessToken),
                writeJson(Map.of("fulfillment", fulfillment))), "发货确认");
    }

    // ------------------------------------------------------------ 解析

    private PlatformCanonical.PlatformOrderRecord parseOrder(JsonNode node) {
        String fulfillmentStatus = text(node, "fulfillment_status");
        boolean cancelled = !node.path("cancelled_at").isMissingNode()
                && !node.path("cancelled_at").isNull();
        boolean fulfillable = !cancelled
                && (fulfillmentStatus == null || "partial".equals(fulfillmentStatus));
        String excludeReason = fulfillable ? null
                : cancelled ? "订单已取消，硬排除不进池"
                        : "订单已履约（" + fulfillmentStatus + "），硬排除不进池";
        List<PlatformCanonical.PlatformOrderLine> lines = new ArrayList<>();
        for (JsonNode li : node.path("line_items")) {
            lines.add(new PlatformCanonical.PlatformOrderLine(
                    li.path("id").asText(null), text(li, "sku"),
                    li.path("quantity").asInt(0), text(li, "name"),
                    decimal(li, "price")));
        }
        JsonNode addr = node.path("shipping_address");
        return new PlatformCanonical.PlatformOrderRecord(
                node.path("id").asText(null), text(node, "name"),
                fulfillmentStatus + "/" + text(node, "financial_status"),
                fulfillable, cancelled, excludeReason,
                text(node, "location_id"), text(node, "location_id"),
                text(addr, "name"), text(addr, "country_code"),
                text(addr, "province_code"), text(addr, "city"),
                text(addr, "address1"), text(addr, "zip"),
                decimal(node, "total_price"), text(node, "currency"),
                instant(node, "created_at"), instant(node, "updated_at"),
                lines, Map.of());
    }

    private String apiBase(PlatformCanonical.ShopRef shop) {
        return "https://" + shop.shopCode() + "/admin/openapi/" + apiVersion;
    }

    private void requireConfigured() {
        if (appKey == null || appKey.isBlank() || appSecret == null
                || appSecret.isBlank() || redirectUri == null
                || redirectUri.isBlank()) {
            throw new PlatformCanonical.PlatformNotConfiguredException(
                    "Shopline 应用凭证未配置"
                            + "（FLEEX_SHOPLINE_APP_KEY/APP_SECRET/REDIRECT_URI），"
                            + "完成 Partner Portal 申请后注入，未联通不冒充已联通");
        }
    }

    /** 深挖五十一轮（§149 写面信封 fail-open 销项）：2xx 体内
     * errors/error 信封此前忽略假成功；空体维持成功（204 合法）。 */
    private void assertNoWriteError(String response, String action) {
        if (response == null || response.isBlank()) {
            return;
        }
        JsonNode root;
        try {
            root = mapper.readTree(response);
        } catch (Exception e) {
            throw new ShoplineTransport.ShoplineApiException("Shopline " + action + " 响应解析失败: " + e.getMessage());
        }
        for (String key : java.util.List.of("errors", "error")) {
            JsonNode node = root.path(key);
            boolean present = (node.isArray() || node.isObject()) ? !node.isEmpty()
                    : node.isTextual() && !node.asText().isBlank();
            if (present) {
                throw new ShoplineTransport.ShoplineApiException("Shopline " + action + " 被拒: "
                        + truncate(node.toString()));
            }
        }
    }

    private String writeJson(Object body) {
        try {
            return mapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new ShoplineTransport.ShoplineApiException(
                    "请求构造失败: " + e.getMessage());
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

    private static Instant instant(JsonNode node, String field) {
        String v = text(node, field);
        return v == null ? null : Instant.parse(v);
    }

    private static String truncate(String s) {
        return s == null ? "" : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
