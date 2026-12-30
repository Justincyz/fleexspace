package com.fleexspace.integration.adapters.walmart;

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
import java.util.UUID;

/**
 * Walmart Marketplace 适配器（D0017 B2 序列第五位，Justin 2026-12-15
 * 排期 Shopify → TikTok → eBay → Amazon → Walmart → Temu →
 * Shopline）：卖家 client-credentials 按店接入、订单拉取进池、
 * 库存绝对量回写、发货确认回传 tracking、webhook 信封解析与验签。
 *
 * <p><b>证据等级明示</b>（调研 route1 §5，2026-12-14 官方摘要实证）：
 * 自有卖家在 Seller Center API Key Management 取 Client ID/Secret，
 * Token API 以 HTTP Basic（client credentials）换 access token、
 * 请求头 {@code WM_SEC.ACCESS_TOKEN}；第三方 Solution Provider 卖家
 * 在 App Store Connect 后 OAuth 授权（scope 分组），Delegated Access
 * 已停发新钥匙、存量 2027-04-30 后失效；{@code GET /v3/orders} /
 * {@code /v3/orders/released} / {@code /v3/orders/{purchaseOrderId}}
 * 拉取（近 180 天、≤200/页）、webhook 订阅
 * {@code POST /v3/webhooks/subscriptions}（eventType 如 PO_CREATED）、
 * 新单 4 小时内 acknowledge；{@code PUT /v3/inventory} 与按 ship
 * node {@code PUT /v3/inventories/{sku}} 更新库存；
 * {@code POST /v3/orders/{purchaseOrderId}/shipping} 回传承运商 +
 * tracking + 发货时间；限流 token bucket 按卖家×API 分配（US 默认
 * All orders 5,000/min、Ship/Ack/Cancel/Refund 各 60/min、Update
 * Inventory 200/min，超限 429）；dynamic sandbox
 * （sandbox.walmartapis.com + {@code WM_SANDBOX: v2} 头、Simulation
 * API 建模拟订单）；Solution Provider 申请官方称约 3–5 周。
 * <b>未核实（第三方转述）</b>：token 有效期 900 秒、订单/库存/发货
 * 字段级嵌套形态、ORDER_UPDATES 事件迁移（转述 2026-12-15 起旧
 * 订单事件弃用）、webhook 签名算法与事件载荷字段、WFS 单识别字段、
 * 费用与非 US 站限流差异。</p>
 *
 * <p><b>接入形态（卖家凭证按店）</b>：与 Shopify custom app 同构——
 * 客户卖家交付自有 Client ID/Secret，运营经 custom token 面以
 * {@code clientId:clientSecret} 录入（AES-GCM 密文落库、永不回显）；
 * access token 为短令牌不落库，业务调用时现换（每次一调 Token API，
 * 缓存待限流实测后另加，登记待办）。录入校验以换令牌成功为准；
 * 换令牌只能证明凭证有效、无店铺回读接口核对 partnerId 一致
 * （未核实到此类接口），串店风险由运营录入时核对承接，明示登记。
 * Solution Provider App Store OAuth 资质细节未核实、申请未启动，
 * 授权跳转面明示拒绝不冒充可授权。</p>
 *
 * <p>登记店铺约定：shopCode = partnerId（卖家 id）；库存映射约定：
 * platformLocationId 承载 shipNode（有值走按节点更新、无值走默认
 * 节点）；WFS 平台仓单硬排除不进池（识别字段 shipNode.type 转述
 * 未核实）。新单 acknowledge（4 小时口径）通用层暂无触发面，
 * 登记待办不静默跳过。</p>
 */
@Component
@ConditionalOnProperty(name = "fleex.platform.walmart.enabled", havingValue = "true",
        matchIfMissing = true)
public class WalmartPlatformAdapter implements PlatformCanonical.PlatformAdapter {

    public static final String PLATFORM_CODE = "walmart";

    private final WalmartTransport transport;
    private final String svcName;
    private final boolean sandbox;
    private final String apiHost;
    private final ObjectMapper mapper = new ObjectMapper();

    public WalmartPlatformAdapter(WalmartTransport transport,
                                  @Value("${fleex.platform.walmart.svc-name:Fleexspace}") String svcName,
                                  @Value("${fleex.platform.walmart.sandbox:false}") boolean sandbox,
                                  @Value("${fleex.platform.walmart.api-host:https://marketplace.walmartapis.com}") String apiHost) {
        this.transport = transport;
        this.svcName = svcName;
        this.sandbox = sandbox;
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

    /**
     * Solution Provider App Store OAuth 未启动（申请约 3–5 周、资质
     * 细节未核实）：授权跳转明示拒绝，指引卖家凭证录入路径。
     */
    @Override
    public String buildAuthorizeUrl(PlatformCanonical.ShopRef shop, String state) {
        throw notStarted();
    }

    @Override
    public PlatformCanonical.OAuthTokens exchangeCode(PlatformCanonical.ShopRef shop,
                                                      String code) {
        throw notStarted();
    }

    @Override
    public PlatformCanonical.OAuthTokens refreshTokens(PlatformCanonical.ShopRef shop,
                                                       String refreshToken) {
        throw notStarted();
    }

    private PlatformCanonical.PlatformNotConfiguredException notStarted() {
        return new PlatformCanonical.PlatformNotConfiguredException(
                "Walmart Solution Provider App Store OAuth 申请未启动（官方称约 3–5 周、"
                        + "资质细节未核实）；请走卖家凭证录入：客户卖家在 Seller Center "
                        + "API Key Management 取 Client ID/Secret 后经 custom token 面以 "
                        + "clientId:clientSecret 录入，未联通不冒充已联通");
    }

    @Override
    public boolean supportsCustomToken() {
        return true;
    }

    /**
     * 卖家凭证录入校验：以 clientId:clientSecret 换短令牌，成功即
     * 凭证有效。无店铺回读接口核对 partnerId（未核实到），档案回
     * 登记 shopCode，串店由运营录入核对承接（明示登记）。
     */
    @Override
    public PlatformCanonical.ShopProfile verifyCustomToken(PlatformCanonical.ShopRef shop,
                                                           String accessToken) {
        exchangeShortToken(accessToken);
        return new PlatformCanonical.ShopProfile(shop.shopCode(), shop.shopName(),
                null, null);
    }

    /**
     * Token API 换短令牌（Basic client credentials，实证；有效期
     * 900 秒为转述未核实）：短令牌只在内存使用、不落库。
     */
    private String exchangeShortToken(String credentials) {
        String[] pair = credentials == null ? new String[0]
                : credentials.trim().split(":", 2);
        if (pair.length != 2 || pair[0].isBlank() || pair[1].isBlank()) {
            throw new WalmartTransport.WalmartApiException(
                    "Walmart 卖家凭证格式须为 clientId:clientSecret（Seller Center "
                            + "API Key Management 取值）");
        }
        Map<String, String> headers = baseHeaders();
        headers.put("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                (pair[0].trim() + ":" + pair[1].trim())
                        .getBytes(StandardCharsets.UTF_8)));
        String response = transport.request("POST", apiHost + "/v3/token", headers,
                "grant_type=client_credentials", "application/x-www-form-urlencoded");
        String token = text(parse(response, "令牌"), "accessToken");
        if (token == null) {
            throw new WalmartTransport.WalmartApiException(
                    "Walmart 令牌响应缺 accessToken（凭证无效或未获批入驻）: "
                            + truncate(response));
        }
        return token;
    }

    private Map<String, String> baseHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("WM_SVC.NAME", svcName);
        headers.put("WM_QOS.CORRELATION_ID", UUID.randomUUID().toString());
        if (sandbox) {
            // dynamic sandbox（实证）：sandbox host + WM_SANDBOX: v2 头
            headers.put("WM_SANDBOX", "v2");
        }
        return headers;
    }

    private Map<String, String> authHeaders(String credentials) {
        Map<String, String> headers = baseHeaders();
        headers.put("WM_SEC.ACCESS_TOKEN", exchangeShortToken(credentials));
        return headers;
    }

    /**
     * webhook 验签：签名算法未核实（官方口径未打开），本面以连接级
     * secret 做 HMAC-SHA256(rawBody) hex 常量时间比对为占位口径，
     * 联通后按官方口径对齐；无 secret 一律 false（fail-closed，
     * 不放行未验签事件）。
     */
    @Override
    public boolean verifyWebhook(String shopCode, String topic, String signature,
                                 String rawBody) {
        return false;
    }

    @Override
    public boolean verifyWebhookWithSecret(String secret, String shopCode, String topic,
                                           String signature, String rawBody) {
        if (secret == null || secret.isBlank() || signature == null) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            String expected = HexFormat.of().formatHex(mac.doFinal(
                    (rawBody == null ? "" : rawBody).getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                    signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 信封：eventType/partnerId/eventId 在载荷体（字段名转述未核实），
     * 签名由通用层标准头组承载。
     */
    @Override
    public PlatformCanonical.WebhookEnvelope parseWebhookEnvelope(
            Map<String, String> headers, String rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody == null ? "{}" : rawBody);
            return new PlatformCanonical.WebhookEnvelope(
                    text(root, "partnerId"),
                    text(root, "eventType"),
                    text(root, "eventId"),
                    null);
        } catch (Exception e) {
            return new PlatformCanonical.WebhookEnvelope(null, null, null, null);
        }
    }

    @Override
    public boolean isDeauthorizationEvent(String topic) {
        // 解绑/撤销事件名未核实：不臆造主题名，恒 false；卖家撤销
        // 凭证后换令牌失败的既有异常路径承接，事件名复核后补
        return false;
    }

    /**
     * 订单事件只带摘要（转述）：不伪造订单进池，返回 null 走
     * IGNORED_TOPIC + inbox 留痕，订单本体由拉单对账补齐。
     */
    @Override
    public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic,
                                                                   String rawBody) {
        return null;
    }

    /**
     * 订单水位拉取（GET /v3/orders，实证：近 180 天、≤200/页）：
     * createdStartDate 水位 + nextCursor 游标；行状态 Created/
     * Acknowledged 待履约可进池，WFS 平台仓单与已发货/已取消行
     * 硬排除，rawStatus 原样留痕。字段嵌套形态转述未核实。
     * 新单 acknowledge（4 小时口径）暂无通用触发面，登记待办。
     */
    @Override
    public PlatformCanonical.OrderPullPage pullOrders(PlatformCanonical.ShopRef shop,
                                                      String accessToken,
                                                      Instant sinceWatermark,
                                                      String cursor) {
        StringBuilder url = new StringBuilder(apiHost).append("/v3/orders?limit=200");
        if (cursor != null && !cursor.isBlank()) {
            url.append("&nextCursor=").append(enc(cursor));
        } else if (sinceWatermark != null) {
            url.append("&createdStartDate=").append(enc(sinceWatermark.toString()));
        }
        String response = transport.request("GET", url.toString(),
                authHeaders(accessToken), null, "application/json");
        JsonNode list = parse(response, "订单拉取").path("list");
        // 深挖二十一轮信封 fail-closed：list/elements/order 缺失不得空页假成功
        if (!list.isObject() || !list.path("elements").isObject()
                || !list.path("elements").path("order").isArray()) {
            throw new WalmartTransport.WalmartApiException(
                    "Walmart 拉单响应缺 list/elements/order 容器，拒绝假成功空页: "
                            + truncate(response));
        }
        List<PlatformCanonical.PlatformOrderRecord> records = new ArrayList<>();
        Instant watermark = sinceWatermark;
        for (JsonNode node : list.path("elements").path("order")) {
            PlatformCanonical.PlatformOrderRecord record = parseOrder(node);
            records.add(record);
            if (record.platformUpdatedAt() != null
                    && (watermark == null
                            || record.platformUpdatedAt().isAfter(watermark))) {
                watermark = record.platformUpdatedAt();
            }
        }
        return new PlatformCanonical.OrderPullPage(records,
                text(list.path("meta"), "nextCursor"), watermark);
    }

    /**
     * 库存绝对量回写（实证接口）：有 shipNode 走
     * PUT /v3/inventories/{sku} 按节点更新，无则 PUT /v3/inventory
     * 默认节点；批量 feed 为推断/转述，另包。
     */
    @Override
    public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                         PlatformCanonical.InventoryLevelCommand command) {
        Map<String, Object> quantity = new LinkedHashMap<>();
        quantity.put("unit", "EACH");
        quantity.put("amount", command.absoluteQty());
        if (command.platformLocationId() != null
                && !command.platformLocationId().isBlank()) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("shipNode", command.platformLocationId());
            node.put("quantity", quantity);
            assertNoWriteError(transport.request("PUT",
                    apiHost + "/v3/inventories/" + enc(command.platformSku()),
                    authHeaders(accessToken),
                    writeJson(Map.of("inventories", List.of(node))),
                    "application/json"), "库存回写");
        } else {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("sku", command.platformSku());
            body.put("quantity", quantity);
            assertNoWriteError(transport.request("PUT",
                    apiHost + "/v3/inventory?sku=" + enc(command.platformSku()),
                    authHeaders(accessToken), writeJson(body), "application/json"),
                    "库存回写");
        }
    }

    /**
     * 发货确认（POST /v3/orders/{id}/shipping，实证：回传承运商 +
     * tracking + 发货时间；卖家自发货面单自出为推断）。carrierName
     * 承载承运商代码（映射登记待办）；shipDateTime 形态转述未核实，
     * 暂以 epoch 毫秒。
     */
    @Override
    public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                PlatformCanonical.ShipmentConfirmation confirmation) {
        List<Map<String, Object>> orderLines = new ArrayList<>();
        for (PlatformCanonical.PlatformOrderLine line : confirmation.lines()) {
            Map<String, Object> tracking = new LinkedHashMap<>();
            tracking.put("shipDateTime", Instant.now().toEpochMilli());
            tracking.put("carrierName", Map.of("carrier",
                    confirmation.carrierName() == null ? "OTHER"
                            : confirmation.carrierName()));
            tracking.put("methodCode", "Standard");
            tracking.put("trackingNumber", confirmation.trackingNo());
            Map<String, Object> status = new LinkedHashMap<>();
            status.put("status", "Shipped");
            status.put("statusQuantity", Map.of(
                    "unitOfMeasurement", "EACH", "amount", String.valueOf(line.qty())));
            status.put("trackingInfo", tracking);
            Map<String, Object> orderLine = new LinkedHashMap<>();
            orderLine.put("lineNumber", line.externalLineId());
            orderLine.put("orderLineStatuses",
                    Map.of("orderLineStatus", List.of(status)));
            orderLines.add(orderLine);
        }
        Map<String, Object> body = Map.of("orderShipment",
                Map.of("orderLines", Map.of("orderLine", orderLines)));
        assertNoWriteError(transport.request("POST",
                apiHost + "/v3/orders/" + enc(confirmation.platformOrderId())
                        + "/shipping",
                authHeaders(accessToken), writeJson(body), "application/json"),
                "发货确认");
    }

    // ------------------------------------------------------------ 解析

    private PlatformCanonical.PlatformOrderRecord parseOrder(JsonNode node) {
        List<PlatformCanonical.PlatformOrderLine> lines = new ArrayList<>();
        String rawStatus = null;
        boolean anyFulfillableLine = false;
        BigDecimal declared = null;
        String currency = null;
        for (JsonNode line : node.path("orderLines").path("orderLine")) {
            String status = null;
            for (JsonNode s : line.path("orderLineStatuses").path("orderLineStatus")) {
                status = text(s, "status");
            }
            if (rawStatus == null) {
                rawStatus = status;
            }
            // 行状态口径（转述，未核实）：Created/Acknowledged 待履约
            if ("Created".equals(status) || "Acknowledged".equals(status)) {
                anyFulfillableLine = true;
            }
            int qty = line.path("orderLineQuantity").path("amount").asInt(0);
            BigDecimal lineAmount = null;
            for (JsonNode charge : line.path("charges").path("charge")) {
                if ("PRODUCT".equals(text(charge, "chargeType"))) {
                    JsonNode amount = charge.path("chargeAmount");
                    lineAmount = decimal(amount, "amount");
                    currency = text(amount, "currency");
                    if (lineAmount != null) {
                        declared = declared == null ? lineAmount
                                : declared.add(lineAmount);
                    }
                }
            }
            lines.add(new PlatformCanonical.PlatformOrderLine(
                    text(line, "lineNumber"),
                    text(line.path("item"), "sku"), qty,
                    text(line.path("item"), "productName"),
                    lineAmount == null || qty <= 0 ? null
                            : lineAmount.divide(BigDecimal.valueOf(qty), 4,
                                    java.math.RoundingMode.HALF_UP)));
        }
        String shipNodeType = text(node.path("shipNode"), "type");
        boolean wfs = shipNodeType != null && shipNodeType.toUpperCase().contains("WFS");
        // 深挖二十一轮：全部行已取消才置位订单取消（部分行取消仍履约余行）
        boolean cancelled = !lines.isEmpty() && !anyFulfillableLine
                && rawStatus != null && rawStatus.toUpperCase().contains("CANCEL");
        boolean fulfillable = anyFulfillableLine && !wfs && !cancelled;
        String excludeReason = fulfillable ? null
                : cancelled ? "订单已取消，硬排除不进池"
                        : wfs ? "WFS 平台仓单由 Walmart 履约，硬排除不进池"
                                : "行状态 " + rawStatus + " 非待履约，硬排除不进池";
        JsonNode addr = node.path("shippingInfo").path("postalAddress");
        Map<String, String> extAttrs = new LinkedHashMap<>();
        if (text(node, "customerOrderId") != null) {
            extAttrs.put("customerOrderId", text(node, "customerOrderId"));
        }
        if (shipNodeType != null) {
            extAttrs.put("shipNodeType", shipNodeType);
        }
        Instant orderDate = epochMilli(node, "orderDate");
        return new PlatformCanonical.PlatformOrderRecord(
                text(node, "purchaseOrderId"), text(node, "purchaseOrderId"),
                rawStatus, fulfillable, cancelled, excludeReason, shipNodeType, null,
                text(addr, "name"), text(addr, "country"),
                text(addr, "state"), text(addr, "city"),
                text(addr, "address1"), text(addr, "postalCode"),
                declared, currency, orderDate, orderDate, lines, extAttrs);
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
            throw new WalmartTransport.WalmartApiException("Walmart " + action + " 响应解析失败: " + e.getMessage());
        }
        for (String key : java.util.List.of("errors", "error")) {
            JsonNode node = root.path(key);
            boolean present = (node.isArray() || node.isObject()) ? !node.isEmpty()
                    : node.isTextual() && !node.asText().isBlank();
            if (present) {
                throw new WalmartTransport.WalmartApiException("Walmart " + action + " 被拒: "
                        + truncate(node.toString()));
            }
        }
    }

    private JsonNode parse(String response, String action) {
        try {
            return mapper.readTree(response);
        } catch (Exception e) {
            throw new WalmartTransport.WalmartApiException(
                    "Walmart " + action + " 响应解析失败: " + e.getMessage());
        }
    }

    private String writeJson(Object body) {
        try {
            return mapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new WalmartTransport.WalmartApiException(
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

    private static Instant epochMilli(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null
                : Instant.ofEpochMilli(v.asLong());
    }

    private static String truncate(String s) {
        return s == null ? "" : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
