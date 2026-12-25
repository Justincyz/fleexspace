package com.fleexspace.integration.adapters.shopify;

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shopify 适配器（D0017 B2 首发，A 型订单管理口径，规格 §11.1.4.2 裁决 5）：
 * OAuth authorization code grant 按店授权（offline token，临期刷新轮换）、
 * webhook HMAC-SHA256 base64 验签、GraphQL orders 水位拉取、
 * inventorySetQuantities 绝对量回写、fulfillmentCreate 发货确认。
 * 字段口径以 shopify.dev 官方文档为准（调研 route1 §1 实证）；
 * 应用凭证经环境变量注入，未配置时明示拒绝，不冒充已联通。
 * 作业单元是 FulfillmentOrder：只履约分配给己方位置且 OPEN 的单，
 * 分配给他人位置/平台仓的单硬排除（规格 §11.1.4.3）。
 */
@Component
@ConditionalOnProperty(name = "fleex.platform.shopify.enabled", havingValue = "true",
        matchIfMissing = true)
public class ShopifyPlatformAdapter implements PlatformCanonical.PlatformAdapter {

    public static final String PLATFORM_CODE = "shopify";

    private final ShopifyTransport transport;
    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final String scopes;
    private final String apiVersion;
    private final ObjectMapper mapper = new ObjectMapper();

    public ShopifyPlatformAdapter(ShopifyTransport transport,
                                  @Value("${fleex.platform.shopify.client-id:}") String clientId,
                                  @Value("${fleex.platform.shopify.client-secret:}") String clientSecret,
                                  @Value("${fleex.platform.shopify.redirect-uri:}") String redirectUri,
                                  @Value("${fleex.platform.shopify.scopes:read_orders,write_orders,read_inventory,write_inventory,read_fulfillments,write_fulfillments}") String scopes,
                                  @Value("${fleex.platform.shopify.api-version:2025-01}") String apiVersion) {
        this.transport = transport;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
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

    @Override
    public String buildAuthorizeUrl(PlatformCanonical.ShopRef shop, String state) {
        requireConfigured();
        return "https://" + shop.shopCode() + "/admin/oauth/authorize"
                + "?client_id=" + enc(clientId)
                + "&scope=" + enc(scopes)
                + "&redirect_uri=" + enc(redirectUri)
                + "&state=" + enc(state);
    }

    @Override
    public PlatformCanonical.OAuthTokens exchangeCode(PlatformCanonical.ShopRef shop, String code) {
        requireConfigured();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("client_id", clientId);
        body.put("client_secret", clientSecret);
        body.put("code", code);
        // expiring offline token（access 临期 + refresh 轮换，规格 §11.1.2.2）
        body.put("expiring", 1);
        return tokenRequest(shop, body);
    }

    @Override
    public PlatformCanonical.OAuthTokens refreshTokens(PlatformCanonical.ShopRef shop,
                                                       String refreshToken) {
        requireConfigured();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("client_id", clientId);
        body.put("client_secret", clientSecret);
        body.put("grant_type", "refresh_token");
        body.put("refresh_token", refreshToken);
        return tokenRequest(shop, body);
    }

    private PlatformCanonical.OAuthTokens tokenRequest(PlatformCanonical.ShopRef shop,
                                                       Map<String, Object> body) {
        String json;
        try {
            json = mapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new ShopifyTransport.ShopifyApiException("令牌请求构造失败: " + e.getMessage());
        }
        String response = transport.postJson(
                "https://" + shop.shopCode() + "/admin/oauth/access_token", Map.of(), json);
        try {
            JsonNode root = mapper.readTree(response);
            String access = text(root, "access_token");
            if (access == null) {
                throw new ShopifyTransport.ShopifyApiException("Shopify 令牌响应缺 access_token: "
                        + truncate(response));
            }
            Instant now = Instant.now();
            long expiresIn = root.path("expires_in").asLong(0);
            long refreshExpiresIn = root.path("refresh_token_expires_in").asLong(0);
            return new PlatformCanonical.OAuthTokens(access, text(root, "refresh_token"),
                    expiresIn > 0 ? now.plusSeconds(expiresIn) : null,
                    refreshExpiresIn > 0 ? now.plusSeconds(refreshExpiresIn) : null,
                    text(root, "scope"));
        } catch (ShopifyTransport.ShopifyApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ShopifyTransport.ShopifyApiException("Shopify 令牌响应解析失败: " + e.getMessage());
        }
    }

    /**
     * custom app token 接入（Justin 2026-12-15 定案）：客户在自己店铺
     * 建 custom app 交付 Admin API access token，不走我方 public app
     * 审核。校验 = 以 token 回读 shop + 实际 scopes，并核对
     * myshopifyDomain 与登记店铺一致（防 token 串店）。
     */
    @Override
    public boolean supportsCustomToken() {
        return true;
    }

    @Override
    public PlatformCanonical.ShopProfile verifyCustomToken(PlatformCanonical.ShopRef shop,
                                                           String accessToken) {
        String query = "{ shop { name myshopifyDomain currencyCode }"
                + " currentAppInstallation { accessScopes { handle } } }";
        JsonNode data = graphql(shop, accessToken, query, Map.of());
        JsonNode shopNode = data.path("shop");
        String domain = text(shopNode, "myshopifyDomain");
        if (domain == null || !domain.equalsIgnoreCase(shop.shopCode())) {
            throw new ShopifyTransport.ShopifyApiException(
                    "custom app token 所属店铺与登记不一致: token 店铺=" + domain
                            + "，登记店铺=" + shop.shopCode());
        }
        List<String> handles = new ArrayList<>();
        for (JsonNode scope : data.path("currentAppInstallation").path("accessScopes")) {
            String handle = text(scope, "handle");
            if (handle != null) {
                handles.add(handle);
            }
        }
        return new PlatformCanonical.ShopProfile(domain, text(shopNode, "name"),
                text(shopNode, "currencyCode"),
                handles.isEmpty() ? null : String.join(",", handles));
    }

    /** webhook 验签：HMAC-SHA256(rawBody, app secret) base64，与头常量时间比较。 */
    @Override
    public boolean verifyWebhook(String shopCode, String topic, String signature, String rawBody) {
        return verifyWithSecret(clientSecret, signature, rawBody);
    }

    /** custom app webhook 以客户 app 的 API secret key 验签（随店不同）。 */
    @Override
    public boolean verifyWebhookWithSecret(String secret, String shopCode, String topic,
                                           String signature, String rawBody) {
        return verifyWithSecret(secret, signature, rawBody);
    }

    private boolean verifyWithSecret(String secret, String signature, String rawBody) {
        if (secret == null || secret.isBlank() || signature == null) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = Base64.getEncoder().encodeToString(
                    mac.doFinal((rawBody == null ? "" : rawBody).getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                    signature.trim().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean isDeauthorizationEvent(String topic) {
        return "app/uninstalled".equals(topic);
    }

    /** 订单类 webhook 载荷（REST 形态订单对象）→ 标准订单。 */
    @Override
    public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic, String rawBody) {
        if (topic == null || !topic.startsWith("orders/")) {
            return null;
        }
        try {
            return parseRestOrder(topic, mapper.readTree(rawBody));
        } catch (Exception e) {
            throw new ShopifyTransport.ShopifyApiException("Shopify webhook 订单解析失败: "
                    + e.getMessage());
        }
    }

    @Override
    public PlatformCanonical.OrderPullPage pullOrders(PlatformCanonical.ShopRef shop,
                                                      String accessToken, Instant sinceWatermark,
                                                      String cursor) {
        String query = "query($cursor:String){ orders(first:50, after:$cursor, "
                + "query:\"updated_at:>=" + (sinceWatermark == null ? "1970-01-01T00:00:00Z"
                        : sinceWatermark.toString()) + "\") {"
                + " pageInfo { hasNextPage endCursor }"
                + " nodes { id name createdAt updatedAt cancelledAt displayFinancialStatus"
                + " displayFulfillmentStatus currencyCode"
                + " totalPriceSet { shopMoney { amount currencyCode } }"
                + " shippingAddress { name countryCode provinceCode city address1 zip }"
                + " lineItems(first:100) { pageInfo { hasNextPage } nodes { id sku quantity name"
                + " variant { id inventoryItem { id } }"
                + " originalUnitPriceSet { shopMoney { amount } } } }"
                + " fulfillmentOrders(first:10) { pageInfo { hasNextPage } nodes { id status"
                + " assignedLocation { location { id } } supportedActions { action } } }"
                + " } } }";
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("cursor", cursor);
        JsonNode data = graphql(shop, accessToken, query, variables);
        // 深挖二十一轮信封 fail-closed：容器缺失不得空页假成功/截断推进水位
        JsonNode orders = data.path("orders");
        if (!orders.isObject() || !orders.path("nodes").isArray()
                || !orders.path("pageInfo").isObject()
                || !orders.path("pageInfo").path("hasNextPage").isBoolean()) {
            throw new ShopifyTransport.ShopifyApiException(
                    "Shopify 拉单响应缺 orders/nodes/pageInfo 容器，拒绝假成功空页: "
                            + truncate(data.toString()));
        }
        List<PlatformCanonical.PlatformOrderRecord> records = new ArrayList<>();
        Instant watermark = sinceWatermark;
        for (JsonNode node : orders.path("nodes")) {
            PlatformCanonical.PlatformOrderRecord record = parseGraphqlOrder(node);
            records.add(record);
            if (record.platformUpdatedAt() != null
                    && (watermark == null || record.platformUpdatedAt().isAfter(watermark))) {
                watermark = record.platformUpdatedAt();
            }
        }
        JsonNode pageInfo = orders.path("pageInfo");
        String next = pageInfo.path("hasNextPage").asBoolean(false)
                ? text(pageInfo, "endCursor") : null;
        if (pageInfo.path("hasNextPage").asBoolean(false)
                && (next == null || next.isBlank())) {
            throw new ShopifyTransport.ShopifyApiException(
                    "Shopify 拉单 hasNextPage=true 但缺 endCursor，拒绝截断推进水位");
        }
        return new PlatformCanonical.OrderPullPage(records, next, watermark);
    }

    @Override
    public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                         PlatformCanonical.InventoryLevelCommand command) {
        if (command.platformInventoryItemId() == null || command.platformLocationId() == null) {
            throw new ShopifyTransport.ShopifyApiException(
                    "库存回写缺 inventoryItemId/locationId 映射（SKU " + command.platformSku() + "）");
        }
        String mutation = "mutation($input:InventorySetQuantitiesInput!){"
                + " inventorySetQuantities(input:$input){ inventoryAdjustmentGroup { id }"
                + " userErrors { field message } } }";
        Map<String, Object> quantity = new LinkedHashMap<>();
        quantity.put("inventoryItemId", command.platformInventoryItemId());
        quantity.put("locationId", command.platformLocationId());
        quantity.put("quantity", command.absoluteQty());
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("name", "available");
        input.put("reason", "correction");
        input.put("quantities", List.of(quantity));
        JsonNode data = graphql(shop, accessToken, mutation, Map.of("input", input));
        assertNoUserErrors(data.path("inventorySetQuantities").path("userErrors"), "库存回写");
    }

    @Override
    public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                PlatformCanonical.ShipmentConfirmation confirmation) {
        if (confirmation.platformFulfillmentRef() == null
                || confirmation.platformFulfillmentRef().isBlank()) {
            throw new ShopifyTransport.ShopifyApiException(
                    "发货确认缺 FulfillmentOrder 引用（订单 " + confirmation.platformOrderId() + "）");
        }
        String mutation = "mutation($fulfillment:FulfillmentInput!){"
                + " fulfillmentCreate(fulfillment:$fulfillment){ fulfillment { id status }"
                + " userErrors { field message } } }";
        Map<String, Object> tracking = new LinkedHashMap<>();
        tracking.put("number", confirmation.trackingNo());
        if (confirmation.carrierName() != null) {
            tracking.put("company", confirmation.carrierName());
        }
        Map<String, Object> lineItemsByFulfillmentOrder = new LinkedHashMap<>();
        lineItemsByFulfillmentOrder.put("fulfillmentOrderId",
                confirmation.platformFulfillmentRef());
        Map<String, Object> fulfillment = new LinkedHashMap<>();
        fulfillment.put("lineItemsByFulfillmentOrder", List.of(lineItemsByFulfillmentOrder));
        fulfillment.put("trackingInfo", tracking);
        fulfillment.put("notifyCustomer", confirmation.notifyCustomer());
        JsonNode data = graphql(shop, accessToken, mutation, Map.of("fulfillment", fulfillment));
        assertNoUserErrors(data.path("fulfillmentCreate").path("userErrors"), "发货确认");
    }

    // ------------------------------------------------------------ 解析

    private PlatformCanonical.PlatformOrderRecord parseGraphqlOrder(JsonNode node) {
        // 深挖二十三轮：嵌套连接截断 fail-closed。此前 lineItems first:100 /
        // fulfillmentOrders first:10 无 pageInfo，>100 行单静默少行进池且水位
        // 推进；前 10 个履约单无 OPEN、第 11 个 OPEN 时误判硬排除。真嵌套
        // 分页续拉须真实店铺联通核实（登记），现先整页抛错、水位不推进、
        // 异常落点可见（毒单阻塞该店拉单是 fail-closed 取舍，逐单隔离待
        // SPI 裁定）。pageInfo 缺失（旧模拟报文）不误伤，仅明确 true 抛错。
        if (node.path("lineItems").path("pageInfo").path("hasNextPage").asBoolean(false)
                || node.path("fulfillmentOrders").path("pageInfo").path("hasNextPage")
                        .asBoolean(false)) {
            throw new ShopifyTransport.ShopifyApiException(
                    "Shopify 订单嵌套连接未走完（lineItems/fulfillmentOrders hasNextPage=true，"
                            + "订单 " + text(node, "id") + "），拒绝截断进池/误判硬排除");
        }
        String locationId = null;
        String fulfillmentRef = null;
        boolean fulfillable = false;
        String excludeReason = null;
        for (JsonNode fo : node.path("fulfillmentOrders").path("nodes")) {
            String status = text(fo, "status");
            if ("OPEN".equals(status) || "IN_PROGRESS".equals(status)) {
                fulfillable = true;
                fulfillmentRef = text(fo, "id");
                locationId = text(fo.path("assignedLocation").path("location"), "id");
                break;
            }
        }
        // 深挖二十一轮：cancelledAt 置位取消语义（传播存量池单），
        // 区别于已履约/分配他人位置的一般硬排除
        boolean cancelled = node.hasNonNull("cancelledAt");
        if (cancelled) {
            fulfillable = false;
            excludeReason = "订单已取消，硬排除不进池";
        } else if (!fulfillable) {
            excludeReason = "无 OPEN 履约单（已履约/分配他人位置），硬排除不进池";
        }
        List<PlatformCanonical.PlatformOrderLine> lines = new ArrayList<>();
        for (JsonNode li : node.path("lineItems").path("nodes")) {
            lines.add(new PlatformCanonical.PlatformOrderLine(text(li, "id"), text(li, "sku"),
                    li.path("quantity").asInt(0), text(li, "name"),
                    decimal(li.path("originalUnitPriceSet").path("shopMoney"), "amount")));
        }
        JsonNode addr = node.path("shippingAddress");
        JsonNode money = node.path("totalPriceSet").path("shopMoney");
        return new PlatformCanonical.PlatformOrderRecord(
                normalizeOrderId(text(node, "id")), text(node, "name"),
                text(node, "displayFulfillmentStatus") + "/" + text(node, "displayFinancialStatus"),
                fulfillable, cancelled, excludeReason, locationId, fulfillmentRef,
                text(addr, "name"), text(addr, "countryCode"), text(addr, "provinceCode"),
                text(addr, "city"), text(addr, "address1"), text(addr, "zip"),
                decimal(money, "amount"), text(money, "currencyCode"),
                instant(node, "createdAt"), instant(node, "updatedAt"),
                lines, Map.of());
    }

    private PlatformCanonical.PlatformOrderRecord parseRestOrder(String topic, JsonNode node) {
        String fulfillmentStatus = text(node, "fulfillment_status");
        // 深挖二十一轮：此前不看 cancelled_at/topic，已取消未履约单
        // fulfillment_status=null 被判可履约进池
        boolean cancelled = node.hasNonNull("cancelled_at")
                || "orders/cancelled".equals(topic);
        boolean fulfillable = !cancelled
                && (fulfillmentStatus == null || "partial".equals(fulfillmentStatus));
        List<PlatformCanonical.PlatformOrderLine> lines = new ArrayList<>();
        for (JsonNode li : node.path("line_items")) {
            lines.add(new PlatformCanonical.PlatformOrderLine(
                    li.path("id").asText(null), text(li, "sku"), li.path("quantity").asInt(0),
                    text(li, "name"), decimal(li, "price")));
        }
        JsonNode addr = node.path("shipping_address");
        return new PlatformCanonical.PlatformOrderRecord(
                node.path("id").asText(null), text(node, "name"),
                fulfillmentStatus + "/" + text(node, "financial_status"),
                fulfillable, cancelled,
                fulfillable ? null : cancelled ? "订单已取消，硬排除不进池"
                        : "订单已履约，硬排除不进池",
                text(node, "location_id"), null,
                text(addr, "name"), text(addr, "country_code"), text(addr, "province_code"),
                text(addr, "city"), text(addr, "address1"), text(addr, "zip"),
                decimal(node, "total_price"), text(node, "currency"),
                instant(node, "created_at"), instant(node, "updated_at"),
                lines, Map.of());
    }

    private JsonNode graphql(PlatformCanonical.ShopRef shop, String accessToken, String query,
                             Map<String, Object> variables) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("variables", variables);
        String json;
        try {
            json = mapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new ShopifyTransport.ShopifyApiException("GraphQL 请求构造失败: " + e.getMessage());
        }
        String url = "https://" + shop.shopCode() + "/admin/api/" + apiVersion + "/graphql.json";
        String response = transport.postJson(url,
                Map.of("X-Shopify-Access-Token", accessToken), json);
        try {
            JsonNode root = mapper.readTree(response);
            if (root.path("errors").isArray() && !root.path("errors").isEmpty()) {
                throw new ShopifyTransport.ShopifyApiException("Shopify GraphQL 错误: "
                        + truncate(root.path("errors").toString()));
            }
            // 深挖二十一轮信封 fail-closed：缺 data 不得回空节点假成功
            if (!root.path("data").isObject()) {
                throw new ShopifyTransport.ShopifyApiException(
                        "Shopify GraphQL 响应缺 data 容器，拒绝假成功: "
                                + truncate(response));
            }
            return root.path("data");
        } catch (ShopifyTransport.ShopifyApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ShopifyTransport.ShopifyApiException("Shopify GraphQL 响应解析失败: "
                    + e.getMessage());
        }
    }

    private void assertNoUserErrors(JsonNode userErrors, String action) {
        // 查询已显式请求 userErrors：缺失/非数组即信封异常，不得假报成功
        if (!userErrors.isArray()) {
            throw new ShopifyTransport.ShopifyApiException(
                    "Shopify " + action + " 响应缺 userErrors 容器，拒绝假报成功");
        }
        if (!userErrors.isEmpty()) {
            throw new ShopifyTransport.ShopifyApiException(
                    "Shopify " + action + " userErrors: " + truncate(userErrors.toString()));
        }
    }

    private void requireConfigured() {
        if (clientId == null || clientId.isBlank() || clientSecret == null
                || clientSecret.isBlank() || redirectUri == null || redirectUri.isBlank()) {
            throw new PlatformCanonical.PlatformNotConfiguredException(
                    "Shopify 应用凭证未配置（FLEEX_SHOPIFY_CLIENT_ID/SECRET/REDIRECT_URI），"
                            + "完成开发者申请后注入，骨架期不冒充已联通");
        }
    }

    /** 深挖二十一轮：拉单 gid 与 webhook 数字 id 归一同键（双通道判重/取消传播）。 */
    private static String normalizeOrderId(String id) {
        String prefix = "gid://shopify/Order/";
        return id != null && id.startsWith(prefix) ? id.substring(prefix.length()) : id;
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
