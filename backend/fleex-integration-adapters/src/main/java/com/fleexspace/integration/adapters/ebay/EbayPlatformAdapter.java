package com.fleexspace.integration.adapters.ebay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * eBay 适配器（D0017 B2 序列第三位，Justin 2026-12-15 排期
 * Shopify → TikTok → eBay → Amazon → Walmart → Temu → Shopline）：
 * OAuth 2.0 authorization code 按店授权（scope sell.fulfillment /
 * sell.inventory）、Sell Fulfillment getOrders 水位拉取进池、
 * Sell Inventory bulkUpdatePriceQuantity 库存绝对量回写、
 * createShippingFulfillment 发货确认回传 tracking、
 * Notification API webhook（x-ebay-signature ECDSA 验签）。
 *
 * <p><b>证据等级明示</b>（调研 route1 §4，2026-12-14 官方摘要实证）：
 * OAuth+scope、getOrders/createShippingFulfillment、bulkUpdatePriceQuantity
 * （≤25 offers/次）、Notification topic 与 challenge/ECC 签名机制、
 * 开发者免费约 1 工作日、Sandbox keyset 为实证；token 有效期
 * （access 约 2 小时/refresh 约 18 个月）、部分接口数字签名强制范围、
 * Sell 各 API 默认日配额、webhook 订单事件生命周期覆盖为第三方转述、
 * <b>未核实（官方）</b>。字段级形态（订单/地址/金额嵌套）按转述实现，
 * Developers Program 注册 + Sandbox 联通后逐项复核。凭证经环境变量
 * 注入，未配置明示拒绝；替身测试回放转述形态载荷，不冒充已联通。</p>
 *
 * <p>登记店铺约定：shopCode = eBay 卖家用户名（seller username，
 * webhook 载荷 data.username 对齐）；库存映射约定：
 * platformInventoryItemId 承载 offerId（bulkUpdatePriceQuantity 按
 * offer 更新数量，SKU 只是 join key），缺失明示拒绝。</p>
 */
@Component
@ConditionalOnProperty(name = "fleex.platform.ebay.enabled", havingValue = "true",
        matchIfMissing = true)
public class EbayPlatformAdapter implements PlatformCanonical.PlatformAdapter {

    public static final String PLATFORM_CODE = "ebay";

    private final EbayTransport transport;
    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final String scopes;
    private final String authorizeHost;
    private final String apiHost;
    private final ObjectMapper mapper = new ObjectMapper();

    public EbayPlatformAdapter(EbayTransport transport,
                               @Value("${fleex.platform.ebay.client-id:}") String clientId,
                               @Value("${fleex.platform.ebay.client-secret:}") String clientSecret,
                               @Value("${fleex.platform.ebay.redirect-uri:}") String redirectUri,
                               @Value("${fleex.platform.ebay.scopes:https://api.ebay.com/oauth/api_scope/sell.fulfillment https://api.ebay.com/oauth/api_scope/sell.inventory}") String scopes,
                               @Value("${fleex.platform.ebay.authorize-host:https://auth.ebay.com}") String authorizeHost,
                               @Value("${fleex.platform.ebay.api-host:https://api.ebay.com}") String apiHost) {
        this.transport = transport;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri;
        this.scopes = scopes;
        this.authorizeHost = authorizeHost;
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
        return authorizeHost + "/oauth2/authorize"
                + "?client_id=" + enc(clientId)
                + "&redirect_uri=" + enc(redirectUri)
                + "&response_type=code"
                + "&scope=" + enc(scopes)
                + "&state=" + enc(state);
    }

    @Override
    public PlatformCanonical.OAuthTokens exchangeCode(PlatformCanonical.ShopRef shop, String code) {
        requireConfigured();
        return tokenRequest(Map.of(
                "grant_type", "authorization_code",
                "code", code,
                "redirect_uri", redirectUri));
    }

    @Override
    public PlatformCanonical.OAuthTokens refreshTokens(PlatformCanonical.ShopRef shop,
                                                       String refreshToken) {
        requireConfigured();
        PlatformCanonical.OAuthTokens tokens = tokenRequest(Map.of(
                "grant_type", "refresh_token",
                "refresh_token", refreshToken,
                "scope", scopes));
        // eBay refresh 不轮换（转述，未核实）：响应无新 refresh 时保留原值
        return tokens.refreshToken() != null ? tokens
                : new PlatformCanonical.OAuthTokens(tokens.accessToken(), refreshToken,
                        tokens.accessExpiresAt(), tokens.refreshExpiresAt(), tokens.scopes());
    }

    private PlatformCanonical.OAuthTokens tokenRequest(Map<String, String> form) {
        String basic = Base64.getEncoder().encodeToString(
                (clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
        String response = transport.request("POST",
                apiHost + "/identity/v1/oauth2/token",
                Map.of("Authorization", "Basic " + basic),
                formBody(form), "application/x-www-form-urlencoded");
        JsonNode root = parse(response, "令牌");
        String access = text(root, "access_token");
        if (access == null) {
            throw new EbayTransport.EbayApiException(
                    "eBay 令牌响应缺 access_token: " + truncate(response));
        }
        Instant now = Instant.now();
        long expiresIn = root.path("expires_in").asLong(0);
        long refreshExpiresIn = root.path("refresh_token_expires_in").asLong(0);
        return new PlatformCanonical.OAuthTokens(access, text(root, "refresh_token"),
                expiresIn > 0 ? now.plusSeconds(expiresIn) : null,
                refreshExpiresIn > 0 ? now.plusSeconds(refreshExpiresIn) : null,
                text(root, "scope"));
    }

    /**
     * webhook 验签（Notification API，机制实证、细节转述未核实）：
     * x-ebay-signature 头为 JSON {kid, signature, digest}，以 kid 经
     * Commerce Notification public_key 接口取 ECDSA 公钥，对原始载荷
     * 做 SHA256withECDSA 验签。公钥接口需应用级令牌（client
     * credentials）。任何环节失败返回 false，不放行。
     */
    @Override
    public boolean verifyWebhook(String shopCode, String topic, String signature, String rawBody) {
        if (clientId == null || clientId.isBlank() || clientSecret == null
                || clientSecret.isBlank() || signature == null) {
            return false;
        }
        try {
            JsonNode header = mapper.readTree(signature);
            String kid = text(header, "kid");
            String sig = text(header, "signature");
            if (kid == null || sig == null) {
                return false;
            }
            String appToken = tokenRequest(Map.of(
                    "grant_type", "client_credentials",
                    "scope", "https://api.ebay.com/oauth/api_scope")).accessToken();
            String keyResponse = transport.request("GET",
                    apiHost + "/commerce/notification/v1/public_key/" + enc(kid),
                    Map.of("Authorization", "Bearer " + appToken), null, "application/json");
            String publicKey = text(parse(keyResponse, "webhook 公钥"), "key");
            if (publicKey == null) {
                return false;
            }
            var key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(
                    Base64.getDecoder().decode(publicKey)));
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(key);
            verifier.update((rawBody == null ? "" : rawBody).getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getDecoder().decode(sig));
        } catch (Exception e) {
            return false;
        }
    }

    /** 信封：主题/事件 id/卖家用户名在载荷体，签名在 x-ebay-signature 头。 */
    @Override
    public PlatformCanonical.WebhookEnvelope parseWebhookEnvelope(Map<String, String> headers,
                                                                  String rawBody) {
        String signature = null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase("x-ebay-signature")) {
                signature = e.getValue();
            }
        }
        try {
            JsonNode root = mapper.readTree(rawBody == null ? "{}" : rawBody);
            JsonNode metadata = root.path("metadata");
            JsonNode notification = root.path("notification");
            return new PlatformCanonical.WebhookEnvelope(
                    text(notification.path("data"), "username"),
                    text(metadata, "topic"),
                    text(notification, "notificationId"),
                    signature);
        } catch (Exception e) {
            return new PlatformCanonical.WebhookEnvelope(null, null, null, signature);
        }
    }

    @Override
    public boolean isDeauthorizationEvent(String topic) {
        // Marketplace Account Deletion 通知为生产 keyset 前置（实证）；
        // 收到即清令牌（账号删除/解绑同口径）
        return "MARKETPLACE_ACCOUNT_DELETION".equals(topic);
    }

    /**
     * 订单通知只带 orderId 等摘要（转述），不带明细与地址：不伪造
     * 订单进池，返回 null 走 IGNORED_TOPIC + inbox 留痕，订单本体
     * 由拉单对账补齐。若载荷带完整 lineItems，按标准订单解析进池。
     */
    @Override
    public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic, String rawBody) {
        if (topic == null || !topic.contains("ORDER")) {
            return null;
        }
        try {
            JsonNode data = mapper.readTree(rawBody).path("notification").path("data");
            if (!data.path("lineItems").isArray() || data.path("lineItems").isEmpty()) {
                return null;
            }
            return parseOrder(data);
        } catch (EbayTransport.EbayApiException e) {
            throw e;
        } catch (Exception e) {
            throw new EbayTransport.EbayApiException(
                    "eBay webhook 订单解析失败: " + e.getMessage());
        }
    }

    @Override
    public PlatformCanonical.OrderPullPage pullOrders(PlatformCanonical.ShopRef shop,
                                                      String accessToken, Instant sinceWatermark,
                                                      String cursor) {
        int offset = cursor == null || cursor.isBlank() ? 0 : Integer.parseInt(cursor);
        StringBuilder url = new StringBuilder(apiHost)
                .append("/sell/fulfillment/v1/order?limit=100&offset=").append(offset);
        if (sinceWatermark != null) {
            url.append("&filter=").append(enc("lastmodifieddate:[" + sinceWatermark + "..]"));
        }
        String response = transport.request("GET", url.toString(),
                Map.of("Authorization", "Bearer " + accessToken), null, "application/json");
        JsonNode root = parse(response, "订单拉取");
        // 深挖二十一轮信封 fail-closed：orders/total 缺失不得空页/截断收尾
        if (!root.path("orders").isArray() || !root.path("total").isNumber()) {
            throw new EbayTransport.EbayApiException(
                    "eBay 拉单响应缺 orders/total 容器，拒绝假成功空页: "
                            + truncate(response));
        }
        List<PlatformCanonical.PlatformOrderRecord> records = new ArrayList<>();
        Instant watermark = sinceWatermark;
        for (JsonNode node : root.path("orders")) {
            PlatformCanonical.PlatformOrderRecord record = parseOrder(node);
            records.add(record);
            if (record.platformUpdatedAt() != null
                    && (watermark == null || record.platformUpdatedAt().isAfter(watermark))) {
                watermark = record.platformUpdatedAt();
            }
        }
        int total = root.path("total").asInt(records.size());
        String next = offset + records.size() < total
                ? String.valueOf(offset + records.size()) : null;
        return new PlatformCanonical.OrderPullPage(records, next, watermark);
    }

    /**
     * 库存绝对量回写（bulkUpdatePriceQuantity，实证 ≤25 offers/次；
     * 本接口单指令一调）。映射约定：platformInventoryItemId 承载
     * offerId；缺失明示拒绝，不猜。
     */
    @Override
    public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                         PlatformCanonical.InventoryLevelCommand command) {
        String offerId = command.platformInventoryItemId();
        if (offerId == null || offerId.isBlank()) {
            throw new EbayTransport.EbayApiException(
                    "库存回写缺 offerId 映射（SKU " + command.platformSku()
                            + "，platformInventoryItemId 须为 offerId）");
        }
        Map<String, Object> offer = new LinkedHashMap<>();
        offer.put("offerId", offerId);
        offer.put("availableQuantity", command.absoluteQty());
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("sku", command.platformSku());
        request.put("shipToLocationAvailability",
                Map.of("quantity", command.absoluteQty()));
        request.put("offers", List.of(offer));
        String response = transport.request("POST",
                apiHost + "/sell/inventory/v1/bulk_update_price_quantity",
                Map.of("Authorization", "Bearer " + accessToken),
                writeJson(Map.of("requests", List.of(request))), "application/json");
        JsonNode root = parse(response, "库存回写");
        if (!root.path("responses").isArray()) {
            throw new EbayTransport.EbayApiException(
                    "eBay 库存回写响应缺 responses 容器，拒绝假报成功: "
                            + truncate(response));
        }
        for (JsonNode r : root.path("responses")) {
            if (r.path("errors").isArray() && !r.path("errors").isEmpty()) {
                throw new EbayTransport.EbayApiException(
                        "eBay 库存回写被拒: " + truncate(r.path("errors").toString()));
            }
        }
    }

    /**
     * 发货确认（createShippingFulfillment，实证：一包一调、多包重复
     * 调用；面单购买与发货确认拆分，本接口只回传 tracking）。
     * carrierName 承载 eBay shippingCarrierCode（承运商映射登记待办）。
     */
    @Override
    public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                PlatformCanonical.ShipmentConfirmation confirmation) {
        Map<String, Object> body = new LinkedHashMap<>();
        List<Map<String, Object>> lineItems = new ArrayList<>();
        for (PlatformCanonical.PlatformOrderLine line : confirmation.lines()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("lineItemId", line.externalLineId());
            item.put("quantity", line.qty());
            lineItems.add(item);
        }
        body.put("lineItems", lineItems);
        body.put("shippedDate", Instant.now().toString());
        if (confirmation.carrierName() != null) {
            body.put("shippingCarrierCode", confirmation.carrierName());
        }
        body.put("trackingNumber", confirmation.trackingNo());
        assertNoWriteError(transport.request("POST",
                apiHost + "/sell/fulfillment/v1/order/"
                        + enc(confirmation.platformOrderId()) + "/shipping_fulfillment",
                Map.of("Authorization", "Bearer " + accessToken),
                writeJson(body), "application/json"), "发货确认");
    }

    // ------------------------------------------------------------ 解析

    private PlatformCanonical.PlatformOrderRecord parseOrder(JsonNode node) {
        String status = text(node, "orderFulfillmentStatus");
        // 状态口径（转述，未核实）：NOT_STARTED/IN_PROGRESS 待发货可履约；
        // FULFILLED 已发货不进池。rawStatus 原样留痕。
        boolean fulfillable = "NOT_STARTED".equals(status) || "IN_PROGRESS".equals(status);
        // 深挖二十一轮：取消状态置位（cancelStatus 形态转述未核实，
        // 与状态串含 CANCEL 双路识别，rawStatus 留痕）
        String cancelState = text(node.path("cancelStatus"), "cancelState");
        boolean cancelled = (status != null && status.toUpperCase().contains("CANCEL"))
                || (cancelState != null && cancelState.toUpperCase().contains("CANCEL"));
        if (cancelled) {
            fulfillable = false;
        }
        String excludeReason = fulfillable ? null
                : cancelled ? "订单已取消，硬排除不进池"
                        : "状态 " + status + " 非待发货，硬排除不进池";
        List<PlatformCanonical.PlatformOrderLine> lines = new ArrayList<>();
        for (JsonNode li : node.path("lineItems")) {
            lines.add(new PlatformCanonical.PlatformOrderLine(
                    text(li, "lineItemId"), text(li, "sku"),
                    li.path("quantity").asInt(0), text(li, "title"),
                    decimal(li.path("lineItemCost"), "value")));
        }
        JsonNode shipTo = node.path("fulfillmentStartInstructions").path(0)
                .path("shippingStep").path("shipTo");
        JsonNode addr = shipTo.path("contactAddress");
        JsonNode total = node.path("pricingSummary").path("total");
        return new PlatformCanonical.PlatformOrderRecord(
                text(node, "orderId"), text(node, "orderId"), status,
                fulfillable, cancelled, excludeReason, null, null,
                text(shipTo, "fullName"), text(addr, "countryCode"),
                text(addr, "stateOrProvince"), text(addr, "city"),
                text(addr, "addressLine1"), text(addr, "postalCode"),
                decimal(total, "value"), text(total, "currency"),
                instant(node, "creationDate"), instant(node, "lastModifiedDate"),
                lines, Map.of());
    }

    private void requireConfigured() {
        if (clientId == null || clientId.isBlank() || clientSecret == null
                || clientSecret.isBlank() || redirectUri == null || redirectUri.isBlank()) {
            throw new PlatformCanonical.PlatformNotConfiguredException(
                    "eBay 应用凭证未配置（FLEEX_EBAY_CLIENT_ID/CLIENT_SECRET/REDIRECT_URI），"
                            + "完成 Developers Program 注册后注入，未联通不冒充已联通");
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
            throw new EbayTransport.EbayApiException("eBay " + action + " 响应解析失败: " + e.getMessage());
        }
        for (String key : java.util.List.of("errors", "error")) {
            JsonNode node = root.path(key);
            boolean present = (node.isArray() || node.isObject()) ? !node.isEmpty()
                    : node.isTextual() && !node.asText().isBlank();
            if (present) {
                throw new EbayTransport.EbayApiException("eBay " + action + " 被拒: "
                        + truncate(node.toString()));
            }
        }
    }

    private JsonNode parse(String response, String action) {
        try {
            return mapper.readTree(response);
        } catch (Exception e) {
            throw new EbayTransport.EbayApiException(
                    "eBay " + action + " 响应解析失败: " + e.getMessage());
        }
    }

    private String writeJson(Object body) {
        try {
            return mapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new EbayTransport.EbayApiException("请求构造失败: " + e.getMessage());
        }
    }

    private static String formBody(Map<String, String> form) {
        StringBuilder sb = new StringBuilder();
        form.forEach((k, v) -> {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(enc(k)).append('=').append(enc(v));
        });
        return sb.toString();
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
