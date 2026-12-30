package com.fleexspace.integration.adapters.amazon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Amazon SP-API 适配器（D0017 B2 序列第四位，Justin 2026-12-15 排期
 * Shopify → TikTok → eBay → Amazon → Walmart → Temu → Shopline）：
 * Login with Amazon（LWA）OAuth 按卖家授权、Orders 拉取进池、
 * Listings Items 库存绝对量回写、confirmShipment 发货确认回传
 * tracking、Notifications 通知信封解析与 SNS 验签。
 *
 * <p><b>证据等级明示</b>（调研 route1 §3，2026-12-14 官方摘要实证）：
 * LWA OAuth（public app 卖家授权得 refresh token、官方称每年续期；
 * private app 自授权每 app 上限 10）、角色（roles）决定可调操作、
 * 无角色 403、PII 受限操作需 Restricted Data Token（RDT）、受限
 * 角色额外审核、Orders API 现行 v2026-01-01（searchOrders/getOrder，
 * v0 已弃用）、confirmShipment + 所需角色、Notifications 经
 * SQS/EventBridge（非 HTTP webhook）、限流按操作 token bucket、
 * static/dynamic 沙盒、Solution Provider Portal 注册审核与 public
 * app 上架 Appstore 为实证；<b>未核实（第三方转述）</b>：Orders v0
 * 字段形态与本包据此实现的路径/参数（现行 v2026-01-01 字段未打开
 * 官方页）、RDT 请求体形态、Listings Items 库存回写接口形态、
 * order fulfillment feed 批量确认、通知事件名清单与 SNS 转发形态、
 * 生产限流数值、开发者费用与审核周期。Solution Provider 申请未
 * 启动，凭证经环境变量注入、未配置明示拒绝；替身测试回放转述
 * 形态载荷，不冒充已联通。</p>
 *
 * <p><b>PII 口径</b>：收件人地址属受限数据。配置
 * {@code fleex.platform.amazon.pii-enabled=true}（受限角色审核通过
 * 后）时，拉单先以 LWA access token 换 RDT、再以 RDT 调用 Orders
 * 受限操作；未启用时以 LWA token 拉单，地址字段可能缺失——缺失
 * 不伪造，订单照常进池、地址为空由异常/待处理面承接（调研建议：
 * 地址获取为独立授权能力，缺失不丢单）。</p>
 *
 * <p>登记店铺约定：shopCode = sellingPartnerId（卖家 id，通知载荷
 * SellerId 对齐）；marketplaceIds 为应用级配置（区域 host 随之）；
 * 库存映射约定：platformInventoryItemId 承载 productType（Listings
 * Items 按 productType 校验属性），缺失时回落配置默认 productType，
 * 两者皆缺明示拒绝。FBA 单（FulfillmentChannel=AFN）由 Amazon
 * 履约，硬排除不进池（推断，调研 route1 §3 登记）。custom app
 * token 不支持（登记口径）。</p>
 */
@Component
@ConditionalOnProperty(name = "fleex.platform.amazon.enabled", havingValue = "true",
        matchIfMissing = true)
public class AmazonPlatformAdapter implements PlatformCanonical.PlatformAdapter {

    public static final String PLATFORM_CODE = "amazon";

    private final AmazonTransport transport;
    private final String clientId;
    private final String clientSecret;
    private final String applicationId;
    private final String marketplaceIds;
    private final String defaultProductType;
    private final boolean piiEnabled;
    private final String authorizeHost;
    private final String lwaHost;
    private final String apiHost;
    private final ObjectMapper mapper = new ObjectMapper();

    public AmazonPlatformAdapter(AmazonTransport transport,
                                 @Value("${fleex.platform.amazon.client-id:}") String clientId,
                                 @Value("${fleex.platform.amazon.client-secret:}") String clientSecret,
                                 @Value("${fleex.platform.amazon.application-id:}") String applicationId,
                                 @Value("${fleex.platform.amazon.marketplace-ids:}") String marketplaceIds,
                                 @Value("${fleex.platform.amazon.default-product-type:}") String defaultProductType,
                                 @Value("${fleex.platform.amazon.pii-enabled:false}") boolean piiEnabled,
                                 @Value("${fleex.platform.amazon.authorize-host:https://sellercentral.amazon.com}") String authorizeHost,
                                 @Value("${fleex.platform.amazon.lwa-host:https://api.amazon.com}") String lwaHost,
                                 @Value("${fleex.platform.amazon.api-host:https://sellingpartnerapi-na.amazon.com}") String apiHost) {
        this.transport = transport;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.applicationId = applicationId;
        this.marketplaceIds = marketplaceIds;
        this.defaultProductType = defaultProductType;
        this.piiEnabled = piiEnabled;
        this.authorizeHost = authorizeHost;
        this.lwaHost = lwaHost;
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
        return authorizeHost + "/apps/authorize/consent"
                + "?application_id=" + enc(applicationId)
                + "&state=" + enc(state);
    }

    @Override
    public PlatformCanonical.OAuthTokens exchangeCode(PlatformCanonical.ShopRef shop,
                                                      String code) {
        requireConfigured();
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        return tokenRequest(form);
    }

    @Override
    public PlatformCanonical.OAuthTokens refreshTokens(PlatformCanonical.ShopRef shop,
                                                       String refreshToken) {
        requireConfigured();
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", refreshToken);
        PlatformCanonical.OAuthTokens tokens = tokenRequest(form);
        // LWA refresh 不轮换（转述，未核实；官方称 refresh 每年续期）：
        // 响应无新 refresh 时保留原值
        return tokens.refreshToken() != null ? tokens
                : new PlatformCanonical.OAuthTokens(tokens.accessToken(), refreshToken,
                        tokens.accessExpiresAt(), null, tokens.scopes());
    }

    private PlatformCanonical.OAuthTokens tokenRequest(Map<String, String> form) {
        form.put("client_id", clientId);
        form.put("client_secret", clientSecret);
        String response = transport.request("POST", lwaHost + "/auth/o2/token",
                Map.of(), formBody(form), "application/x-www-form-urlencoded");
        JsonNode root = parse(response, "LWA 令牌");
        String access = text(root, "access_token");
        if (access == null) {
            throw new AmazonTransport.AmazonApiException(
                    "Amazon LWA 令牌响应缺 access_token: " + truncate(response));
        }
        long expiresIn = root.path("expires_in").asLong(0);
        return new PlatformCanonical.OAuthTokens(access, text(root, "refresh_token"),
                expiresIn > 0 ? Instant.now().plusSeconds(expiresIn) : null,
                null, null);
    }

    /**
     * 通知验签：Notifications 经 SQS/EventBridge 送达（实证，非 HTTP
     * webhook）；本面承接 SNS 转发形态（转述，未核实）——按 SNS 签名
     * 口径以 SigningCertURL 证书验签（SignatureVersion 1=SHA1withRSA、
     * 2=SHA256withRSA）。证书域名必须为 sns.*.amazonaws.com，否则
     * 拒绝取证（防 SSRF）；任何环节失败返回 false，不放行。SQS/
     * EventBridge 原生摄入（消息基础设施）另包，登记待办。
     */
    @Override
    public boolean verifyWebhook(String shopCode, String topic, String signature,
                                 String rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody == null ? "{}" : rawBody);
            String certUrl = text(root, "SigningCertURL");
            String sig = text(root, "Signature");
            String version = text(root, "SignatureVersion");
            if (certUrl == null || sig == null || version == null) {
                return false;
            }
            String host = URI.create(certUrl).getHost();
            if (host == null || !host.matches("sns\\.[a-z0-9-]+\\.amazonaws\\.com")) {
                return false;
            }
            String pem = transport.request("GET", certUrl, Map.of(), null,
                    "application/x-pem-file");
            PublicKey key = publicKeyFromPem(pem);
            if (key == null) {
                return false;
            }
            StringBuilder canonical = new StringBuilder();
            for (String field : List.of("Message", "MessageId", "Subject",
                    "SubscribeURL", "Timestamp", "Token", "TopicArn", "Type")) {
                String value = text(root, field);
                if (value != null) {
                    canonical.append(field).append('\n').append(value).append('\n');
                }
            }
            Signature verifier = Signature.getInstance(
                    "2".equals(version) ? "SHA256withRSA" : "SHA1withRSA");
            verifier.initVerify(key);
            verifier.update(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getDecoder().decode(sig));
        } catch (Exception e) {
            return false;
        }
    }

    private PublicKey publicKeyFromPem(String pem) {
        try {
            if (pem.contains("BEGIN CERTIFICATE")) {
                return CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(
                                pem.getBytes(StandardCharsets.UTF_8)))
                        .getPublicKey();
            }
            String base64 = pem.replaceAll("-----[^-]+-----", "").replaceAll("\\s", "");
            return KeyFactory.getInstance("RSA").generatePublic(
                    new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 信封：通知类型/卖家 id 在 Message 载荷体（NotificationType /
     * Payload 内 SellerId，转述未核实），事件 id 取 SNS MessageId；
     * 签名在载荷体 Signature 字段，通用层签名位不承载（传 null，
     * 验签在适配器内读载荷体）。
     */
    @Override
    public PlatformCanonical.WebhookEnvelope parseWebhookEnvelope(
            Map<String, String> headers, String rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody == null ? "{}" : rawBody);
            JsonNode message = root.path("Message");
            JsonNode payload = message.isTextual()
                    ? mapper.readTree(message.asText()) : message;
            return new PlatformCanonical.WebhookEnvelope(
                    findText(payload, "SellerId"),
                    text(payload, "NotificationType"),
                    text(root, "MessageId"),
                    null);
        } catch (Exception e) {
            return new PlatformCanonical.WebhookEnvelope(null, null, null, null);
        }
    }

    @Override
    public boolean isDeauthorizationEvent(String topic) {
        // 解绑/授权撤销通知事件名未核实（官方事件清单未打开）：
        // 不臆造主题名，恒 false；卖家在 Seller Central 撤销授权后
        // 刷新失败转 AUTH_EXPIRED 的既有路径承接，事件名复核后补
        return false;
    }

    /**
     * 订单变更通知只带订单号等摘要（转述），不带明细与地址：不伪造
     * 订单进池，返回 null 走 IGNORED_TOPIC + inbox 留痕，订单本体
     * 由拉单对账补齐（轮询对账为调研共识兜底通道）。
     */
    @Override
    public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic,
                                                                   String rawBody) {
        return null;
    }

    /**
     * 订单水位拉取（Orders v0 形态转述实现，现行 v2026-01-01
     * searchOrders 字段未核实，联通后迁移）：LastUpdatedAfter 水位 +
     * NextToken 游标；可履约单逐单拉 orderItems 明细（订单列表不带
     * 行）。PII 启用时先换 RDT 再以 RDT 调用（受限角色审核后开启）。
     * 限流按操作 token bucket（实证机制、生产数值未核实），本面
     * 单页一调，节奏由通用层调度与背压承接。
     */
    @Override
    public PlatformCanonical.OrderPullPage pullOrders(PlatformCanonical.ShopRef shop,
                                                      String accessToken,
                                                      Instant sinceWatermark,
                                                      String cursor) {
        String token = piiEnabled ? restrictedDataToken(accessToken) : accessToken;
        StringBuilder url = new StringBuilder(apiHost)
                .append("/orders/v0/orders?MarketplaceIds=").append(enc(marketplaceIds));
        if (cursor != null && !cursor.isBlank()) {
            url.append("&NextToken=").append(enc(cursor));
        } else if (sinceWatermark != null) {
            url.append("&LastUpdatedAfter=").append(enc(sinceWatermark.toString()));
        }
        String response = transport.request("GET", url.toString(),
                Map.of("x-amz-access-token", token), null, "application/json");
        JsonNode payload = parse(response, "订单拉取").path("payload");
        // 深挖二十一轮信封 fail-closed：payload/Orders 缺失不得空页假成功
        if (!payload.isObject() || !payload.path("Orders").isArray()) {
            throw new AmazonTransport.AmazonApiException(
                    "Amazon 拉单响应缺 payload/Orders 容器，拒绝假成功空页: "
                            + truncate(response));
        }
        List<PlatformCanonical.PlatformOrderRecord> records = new ArrayList<>();
        Instant watermark = sinceWatermark;
        for (JsonNode node : payload.path("Orders")) {
            PlatformCanonical.PlatformOrderRecord record = parseOrder(node);
            if (record.fulfillable()) {
                record = withLines(record, pullOrderItems(record.platformOrderId(), token));
            }
            records.add(record);
            if (record.platformUpdatedAt() != null
                    && (watermark == null
                            || record.platformUpdatedAt().isAfter(watermark))) {
                watermark = record.platformUpdatedAt();
            }
        }
        return new PlatformCanonical.OrderPullPage(records,
                text(payload, "NextToken"), watermark);
    }

    private List<PlatformCanonical.PlatformOrderLine> pullOrderItems(String orderId,
                                                                     String token) {
        String response = transport.request("GET",
                apiHost + "/orders/v0/orders/" + enc(orderId) + "/orderItems",
                Map.of("x-amz-access-token", token), null, "application/json");
        JsonNode itemsPayload = parse(response, "订单明细").path("payload");
        if (!itemsPayload.isObject() || !itemsPayload.path("OrderItems").isArray()) {
            throw new AmazonTransport.AmazonApiException(
                    "Amazon 订单明细响应缺 payload/OrderItems 容器，拒绝空行进池: "
                            + truncate(response));
        }
        List<PlatformCanonical.PlatformOrderLine> lines = new ArrayList<>();
        for (JsonNode item : itemsPayload.path("OrderItems")) {
            JsonNode price = item.path("ItemPrice");
            int qty = item.path("QuantityOrdered").asInt(0);
            BigDecimal amount = decimal(price, "Amount");
            lines.add(new PlatformCanonical.PlatformOrderLine(
                    text(item, "OrderItemId"), text(item, "SellerSKU"), qty,
                    text(item, "Title"),
                    amount == null || qty <= 0 ? null
                            : amount.divide(BigDecimal.valueOf(qty), 4,
                                    java.math.RoundingMode.HALF_UP)));
        }
        return lines;
    }

    /**
     * 换 Restricted Data Token（PII 受限操作，机制实证、请求体形态
     * 转述未核实）：声明受限资源为 Orders 列表/明细的买家信息与
     * 收货地址数据元素。
     */
    private String restrictedDataToken(String accessToken) {
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("method", "GET");
        resource.put("path", "/orders/v0/orders");
        resource.put("dataElements", List.of("buyerInfo", "shippingAddress"));
        String response = transport.request("POST",
                apiHost + "/tokens/2021-03-01/restrictedDataToken",
                Map.of("x-amz-access-token", accessToken),
                writeJson(Map.of("restrictedResources", List.of(resource))),
                "application/json");
        String rdt = text(parse(response, "RDT"), "restrictedDataToken");
        if (rdt == null) {
            throw new AmazonTransport.AmazonApiException(
                    "Amazon RDT 响应缺 restrictedDataToken: " + truncate(response));
        }
        return rdt;
    }

    /**
     * 库存绝对量回写（Listings Items API，转述未核实；批量经 Feeds
     * API 另包）：PATCH listing 的 fulfillment_availability 数量。
     * 映射约定：platformInventoryItemId 承载 productType，缺失回落
     * 配置默认，两者皆缺明示拒绝不猜。
     */
    @Override
    public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                         PlatformCanonical.InventoryLevelCommand command) {
        String productType = command.platformInventoryItemId() != null
                && !command.platformInventoryItemId().isBlank()
                ? command.platformInventoryItemId() : defaultProductType;
        if (productType == null || productType.isBlank()) {
            throw new AmazonTransport.AmazonApiException(
                    "库存回写缺 productType 映射（SKU " + command.platformSku()
                            + "，platformInventoryItemId 须为 productType 或配置默认）");
        }
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("fulfillment_channel_code", "DEFAULT");
        value.put("quantity", command.absoluteQty());
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("op", "replace");
        patch.put("path", "/attributes/fulfillment_availability");
        patch.put("value", List.of(value));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("productType", productType);
        body.put("patches", List.of(patch));
        String response = transport.request("PATCH",
                apiHost + "/listings/2021-08-01/items/" + enc(shop.shopCode())
                        + "/" + enc(command.platformSku())
                        + "?marketplaceIds=" + enc(marketplaceIds),
                Map.of("x-amz-access-token", accessToken),
                writeJson(body), "application/json");
        JsonNode root = parse(response, "库存回写");
        if (root.path("issues").isArray()) {
            for (JsonNode issue : root.path("issues")) {
                if ("ERROR".equals(text(issue, "severity"))) {
                    throw new AmazonTransport.AmazonApiException(
                            "Amazon 库存回写被拒: " + truncate(issue.toString()));
                }
            }
        }
    }

    /**
     * 发货确认（confirmShipment，实证：需 Inventory and Order
     * Tracking 或 Direct to Consumer Shipping (Restricted) 角色；
     * 面单购买与发货确认拆分，本接口只回传 tracking；批量 order
     * fulfillment feed 为转述，另包）。carrierName 承载 carrierCode
     * （承运商映射登记待办）。
     */
    @Override
    public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                PlatformCanonical.ShipmentConfirmation confirmation) {
        List<Map<String, Object>> orderItems = new ArrayList<>();
        for (PlatformCanonical.PlatformOrderLine line : confirmation.lines()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("orderItemId", line.externalLineId());
            item.put("quantity", line.qty());
            orderItems.add(item);
        }
        Map<String, Object> packageDetail = new LinkedHashMap<>();
        packageDetail.put("packageReferenceId",
                confirmation.platformFulfillmentRef() != null
                        ? confirmation.platformFulfillmentRef()
                        : confirmation.trackingNo());
        if (confirmation.carrierName() != null) {
            packageDetail.put("carrierCode", confirmation.carrierName());
        }
        packageDetail.put("trackingNumber", confirmation.trackingNo());
        packageDetail.put("shipDate", Instant.now().toString());
        packageDetail.put("orderItems", orderItems);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("marketplaceId", marketplaceIds.split(",")[0].trim());
        body.put("packageDetail", packageDetail);
        // 深挖五十一轮（§149 写面信封 fail-open 销项）：响应此前忽略，
        // 200 体内 errors 被当确认成功；现 parse 校验错误信封
        String response = transport.request("POST",
                apiHost + "/orders/v0/orders/" + enc(confirmation.platformOrderId())
                        + "/shipmentConfirmation",
                Map.of("x-amz-access-token", accessToken),
                writeJson(body), "application/json");
        if (response != null && !response.isBlank()) {
            parse(response, "发货确认");
        }
    }

    // ------------------------------------------------------------ 解析

    private PlatformCanonical.PlatformOrderRecord parseOrder(JsonNode node) {
        String status = text(node, "OrderStatus");
        String channel = text(node, "FulfillmentChannel");
        // 状态口径（转述，未核实）：MFN 自发货 + Unshipped/
        // PartiallyShipped 待发货可履约；AFN（FBA）由 Amazon 履约
        // 硬排除；其余状态非待发货硬排除。rawStatus 原样留痕。
        boolean fulfillable = "MFN".equals(channel)
                && ("Unshipped".equals(status) || "PartiallyShipped".equals(status));
        boolean cancelled = "Canceled".equals(status) || "Cancelled".equals(status);
        if (cancelled) {
            fulfillable = false;
        }
        String excludeReason = fulfillable ? null
                : cancelled ? "订单已取消，硬排除不进池"
                        : "AFN".equals(channel)
                                ? "FBA 单（AFN）由 Amazon 履约，硬排除不进池"
                                : "状态 " + status + " 非待发货，硬排除不进池";
        JsonNode addr = node.path("ShippingAddress");
        JsonNode total = node.path("OrderTotal");
        Map<String, String> extAttrs = new LinkedHashMap<>();
        if (channel != null) {
            extAttrs.put("fulfillmentChannel", channel);
        }
        if (addr.isMissingNode() || addr.isNull()) {
            // PII 未授权/未返回：地址缺失明示留痕，不伪造、不丢单
            extAttrs.put("pii", piiEnabled ? "RDT_NO_ADDRESS" : "RESTRICTED_NOT_GRANTED");
        }
        return new PlatformCanonical.PlatformOrderRecord(
                text(node, "AmazonOrderId"), text(node, "AmazonOrderId"), status,
                fulfillable, cancelled, excludeReason, text(node, "MarketplaceId"), null,
                text(addr, "Name"), text(addr, "CountryCode"),
                text(addr, "StateOrRegion"), text(addr, "City"),
                text(addr, "AddressLine1"), text(addr, "PostalCode"),
                decimal(total, "Amount"), text(total, "CurrencyCode"),
                instant(node, "PurchaseDate"), instant(node, "LastUpdateDate"),
                List.of(), extAttrs);
    }

    private PlatformCanonical.PlatformOrderRecord withLines(
            PlatformCanonical.PlatformOrderRecord r,
            List<PlatformCanonical.PlatformOrderLine> lines) {
        return new PlatformCanonical.PlatformOrderRecord(
                r.platformOrderId(), r.platformOrderNo(), r.rawStatus(),
                r.fulfillable(), r.cancelled(), r.excludeReason(), r.platformLocationId(),
                r.platformFulfillmentRef(), r.recipientName(), r.recipientCountry(),
                r.recipientState(), r.recipientCity(), r.recipientAddress(),
                r.recipientZip(), r.declaredAmount(), r.declaredCurrency(),
                r.platformCreatedAt(), r.platformUpdatedAt(), lines, r.extAttrs());
    }

    private void requireConfigured() {
        if (blank(clientId) || blank(clientSecret) || blank(applicationId)
                || blank(marketplaceIds)) {
            throw new PlatformCanonical.PlatformNotConfiguredException(
                    "Amazon 应用凭证未配置（FLEEX_AMAZON_CLIENT_ID/CLIENT_SECRET/"
                            + "APPLICATION_ID/MARKETPLACE_IDS），完成 Solution Provider "
                            + "注册与角色审核后注入，未联通不冒充已联通");
        }
    }

    private JsonNode parse(String response, String action) {
        try {
            JsonNode root = mapper.readTree(response);
            // 深挖二十一轮：200 体内 errors 数组此前不查，假成功
            if (root.path("errors").isArray() && !root.path("errors").isEmpty()) {
                throw new AmazonTransport.AmazonApiException("Amazon " + action
                        + " 业务错误: " + truncate(root.path("errors").toString()));
            }
            return root;
        } catch (AmazonTransport.AmazonApiException e) {
            throw e;
        } catch (Exception e) {
            throw new AmazonTransport.AmazonApiException(
                    "Amazon " + action + " 响应解析失败: " + e.getMessage());
        }
    }

    private String writeJson(Object body) {
        try {
            return mapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new AmazonTransport.AmazonApiException("请求构造失败: " + e.getMessage());
        }
    }

    private static String findText(JsonNode node, String field) {
        if (node == null || node.isMissingNode()) {
            return null;
        }
        String direct = text(node, field);
        if (direct != null) {
            return direct;
        }
        for (JsonNode child : node) {
            String found = findText(child, field);
            if (found != null) {
                return found;
            }
        }
        return null;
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

    private static boolean blank(String v) {
        return v == null || v.isBlank();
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
