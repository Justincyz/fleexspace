package com.fleexspace.integration.adapters.temu;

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
 * Temu 适配器（D0017 B2 序列第六位，Justin 2026-12-15 排期
 * Shopify → TikTok → eBay → Amazon → Walmart → Temu →
 * Shopline）：回调授权 code 换 token / 卖家手动授权 token 录入、
 * 每请求签名、订单分页拉取进池、库存绝对量回写、发货确认回传
 * tracking、webhook 信封解析与验签。
 *
 * <p><b>证据等级明示</b>（调研 route1 §6，2026-12-14）：官方仅
 * 核实到 <b>1 个方法页</b>——每请求公共参数 {@code type}（方法名
 * 如 {@code bg.*}）、{@code app_key}、{@code access_token}、
 * {@code sign}、{@code timestamp}（10 位秒、±300 秒），POST 到
 * 区域 router（如 {@code openapi-b-global.temu.com/openapi/router}），
 * 权限包 + app type（private/public）控制可见方法；该方法页尾注
 * 限流示例 {@code MallId: 20times / 1s}（单方法口径）。
 * <b>未核实（第三方转述）</b>：卖家 Seller Center 手动授权选权限
 * 得 access_token 或回调授权 code 经 {@code bg.open.accesstoken.create}
 * 换 token、签名为 MD5、US/EU/Global 三个 host、token 约 3 个月；
 * {@code bg.order.list.v2.get} 分页拉父订单、
 * {@code bg.order.detail.v2.get} 明细、地址单独
 * {@code bg.order.shippinginfo.v2.get} + 解密接口（需地址权限）；
 * {@code bg.local.goods.stock.edit} 更新库存；
 * {@code bg.logistics.shipment.v2.confirm} 回传承运商 ID +
 * tracking（承运商须在 Temu 支持列表、单号格式校验），自发货需
 * 映射 Temu 仓库 ID；webhook 需安全审核 + 注册 HTTPS 回调、订阅
 * 审批可达一周；每 app_key 起始约 20 QPS；Partner Platform 分
 * self-developed app（绑自有 Seller Center 主账号）与 partner
 * app（ERP/WMS 服务多卖家、上架 App Store），需安全/合规问卷与
 * IP 白名单（服务器须在店铺区域、境内云不接受为转述）；本地店
 * vs 跨境店、全托管/半托管接口差异、沙盒机制、费用均未核实。
 * 本包全部方法名/字段/状态名按转述形态实现并逐项标注，凭证经
 * 环境变量注入，未配置明示拒绝；替身测试回放转述形态载荷，
 * <b>未接真实卖家账号、不冒充已联通</b>。Partner Platform 注册后
 * 须登录态逐项复核（见 backend/README §102 清单）。</p>
 *
 * <p>登记店铺约定：shopCode = mallId（店铺 id，字段名转述未
 * 核实）；库存映射约定：platformInventoryItemId 承载
 * {@code goodsId/skuId}，platformLocationId 承载 Temu 仓库 ID；
 * 发货确认 platformFulfillmentRef 承载 Temu 仓库 ID、carrierName
 * 承载 Temu 承运商 ID（支持列表映射登记待办）。全托管（平台仓）
 * 单硬排除不进池；收件地址为单独权限接口，未核实前地址缺失以
 * extAttrs {@code address=SHIPPING_INFO_PERMISSION_REQUIRED} 明示
 * 留痕、不伪造不丢单（同 Amazon PII 口径）。</p>
 */
@Component
@ConditionalOnProperty(name = "fleex.platform.temu.enabled", havingValue = "true",
        matchIfMissing = true)
public class TemuPlatformAdapter implements PlatformCanonical.PlatformAdapter {

    public static final String PLATFORM_CODE = "temu";

    private final TemuTransport transport;
    private final String appKey;
    private final String appSecret;
    private final String authorizeHost;
    private final String routerHost;
    private final ObjectMapper mapper = new ObjectMapper();

    public TemuPlatformAdapter(TemuTransport transport,
                               @Value("${fleex.platform.temu.app-key:}") String appKey,
                               @Value("${fleex.platform.temu.app-secret:}") String appSecret,
                               @Value("${fleex.platform.temu.authorize-host:https://seller.temu.com}") String authorizeHost,
                               @Value("${fleex.platform.temu.router-host:https://openapi-b-global.temu.com}") String routerHost) {
        this.transport = transport;
        this.appKey = appKey;
        this.appSecret = appSecret;
        this.authorizeHost = authorizeHost;
        this.routerHost = routerHost;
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
     * 授权跳转（转述未核实：回调授权形态、授权 host 与参数名待
     * Partner Platform 复核）：app_key + state，回调 code 换 token。
     */
    @Override
    public String buildAuthorizeUrl(PlatformCanonical.ShopRef shop, String state) {
        requireConfigured();
        return authorizeHost + "/open/authorize"
                + "?app_key=" + enc(appKey)
                + "&state=" + enc(state);
    }

    /** code 换 token（方法名转述未核实）：bg.open.accesstoken.create。 */
    @Override
    public PlatformCanonical.OAuthTokens exchangeCode(PlatformCanonical.ShopRef shop,
                                                      String code) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("code", code);
        JsonNode result = call("bg.open.accesstoken.create", null, params);
        String access = firstText(result, "accessToken", "access_token");
        if (access == null) {
            throw new TemuTransport.TemuApiException(
                    "Temu 令牌响应缺 accessToken（授权码无效或权限包未开通）");
        }
        return new PlatformCanonical.OAuthTokens(access, null,
                epochFlexible(result, "expireTime", "expiresIn"), null, null);
    }

    /**
     * refresh 机制未核实（转述 token 约 3 个月、无 refresh 口径）：
     * 明示拒绝并指引重新授权，通用层刷新失败转 AUTH_EXPIRED +
     * 异常队列承接，不冒充可刷新。
     */
    @Override
    public PlatformCanonical.OAuthTokens refreshTokens(PlatformCanonical.ShopRef shop,
                                                       String refreshToken) {
        throw new TemuTransport.TemuApiException(
                "Temu refresh 机制未核实（官方口径待 Partner Platform 复核）；"
                        + "token 到期后须卖家重新授权，不冒充可刷新");
    }

    @Override
    public boolean supportsCustomToken() {
        return true;
    }

    /**
     * 卖家手动授权 token 录入校验（转述：Seller Center 手动授权
     * 选权限得 access_token 后交付）：以订单列表第一页探活，
     * 成功即 token 有效。无店铺回读接口核对 mallId 一致（未核实
     * 到），档案回登记 shopCode，串店由运营录入核对承接（明示
     * 登记，同 Walmart 口径）。
     */
    @Override
    public PlatformCanonical.ShopProfile verifyCustomToken(PlatformCanonical.ShopRef shop,
                                                           String accessToken) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("pageNumber", 1);
        params.put("pageSize", 1);
        call("bg.order.list.v2.get", accessToken, params);
        return new PlatformCanonical.ShopProfile(shop.shopCode(), shop.shopName(),
                null, null);
    }

    /**
     * webhook 验签：签名算法未核实（webhook 需安全审核为转述），
     * 全局口径一律 false；连接级 secret 以 HMAC-SHA256(rawBody)
     * hex 常量时间比对为占位口径，无 secret fail-closed，
     * 联通后按官方口径对齐（同 Walmart 口径）。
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
     * 信封：eventType/mallId/eventId 在载荷体（字段名转述未核实），
     * 签名由通用层标准头组承载。
     */
    @Override
    public PlatformCanonical.WebhookEnvelope parseWebhookEnvelope(
            Map<String, String> headers, String rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody == null ? "{}" : rawBody);
            return new PlatformCanonical.WebhookEnvelope(
                    firstText(root, "mallId", "mall_id"),
                    firstText(root, "eventType", "type"),
                    firstText(root, "eventId", "event_id"),
                    null);
        } catch (Exception e) {
            return new PlatformCanonical.WebhookEnvelope(null, null, null, null);
        }
    }

    @Override
    public boolean isDeauthorizationEvent(String topic) {
        // 解绑/撤销事件名未核实：不臆造主题名，恒 false；卖家撤销
        // 授权后业务调用失败的既有异常路径承接，事件名复核后补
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
     * 订单分页拉取（bg.order.list.v2.get，方法名转述未核实）：
     * pageNumber 游标（cursor 承载页号）+ pageSize=100，水位以
     * updateAfter epoch 秒传入（字段名转述未核实）；待发货可进
     * 池，全托管平台仓单与已发货/已取消硬排除，rawStatus 原样
     * 留痕。地址单独权限接口未核实前不调用、不伪造。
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
                throw new TemuTransport.TemuApiException(
                        "Temu 拉单游标须为页号: " + cursor);
            }
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("pageNumber", page);
        params.put("pageSize", 100);
        if (sinceWatermark != null) {
            params.put("updateAfter", sinceWatermark.getEpochSecond());
        }
        JsonNode result = call("bg.order.list.v2.get", accessToken, params);
        JsonNode items = result.path("pageItems");
        if (!items.isArray()) {
            items = result.path("list");
        }
        // 深挖二十一轮信封 fail-closed：订单容器缺失不得空页假成功
        if (!items.isArray()) {
            throw new TemuTransport.TemuApiException(
                    "Temu 拉单响应缺 pageItems/list 容器，拒绝假成功空页: "
                            + truncate(result.toString()));
        }
        List<PlatformCanonical.PlatformOrderRecord> records = new ArrayList<>();
        Instant watermark = sinceWatermark;
        for (JsonNode node : items) {
            PlatformCanonical.PlatformOrderRecord record = parseOrder(node);
            records.add(record);
            if (record.platformUpdatedAt() != null
                    && (watermark == null
                            || record.platformUpdatedAt().isAfter(watermark))) {
                watermark = record.platformUpdatedAt();
            }
        }
        long total = result.path("total").asLong(-1);
        boolean hasNext = total >= 0
                ? (long) page * 100 < total
                : records.size() == 100;
        return new PlatformCanonical.OrderPullPage(records,
                hasNext ? String.valueOf(page + 1) : null, watermark);
    }

    /**
     * 库存绝对量回写（bg.local.goods.stock.edit，方法名转述未
     * 核实，本地店口径）：映射约定 platformInventoryItemId 承载
     * "goodsId/skuId"，platformLocationId 承载 Temu 仓库 ID；
     * 缺失或格式不对明示拒绝，不猜。跨境店方法名差异未核实。
     */
    @Override
    public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                         PlatformCanonical.InventoryLevelCommand command) {
        String ref = command.platformInventoryItemId();
        if (ref == null || !ref.contains("/")) {
            throw new TemuTransport.TemuApiException(
                    "库存回写缺 goodsId/skuId 映射（SKU " + command.platformSku()
                            + "，platformInventoryItemId 须为 goodsId/skuId）");
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("goodsId", ref.substring(0, ref.indexOf('/')));
        params.put("skuId", ref.substring(ref.indexOf('/') + 1));
        if (command.platformLocationId() != null
                && !command.platformLocationId().isBlank()) {
            params.put("warehouseId", command.platformLocationId());
        }
        params.put("stockQuantity", command.absoluteQty());
        call("bg.local.goods.stock.edit", accessToken, params);
    }

    /**
     * 发货确认（bg.logistics.shipment.v2.confirm，方法名转述未
     * 核实：回传承运商 ID + tracking，承运商须在 Temu 支持列表、
     * 单号格式校验）。carrierName 承载 Temu 承运商 ID（映射登记
     * 待办），platformFulfillmentRef 承载 Temu 仓库 ID（自发货
     * 需映射仓库 ID，转述）。
     */
    @Override
    public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                PlatformCanonical.ShipmentConfirmation confirmation) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("parentOrderSn", confirmation.platformOrderId());
        if (confirmation.platformFulfillmentRef() != null
                && !confirmation.platformFulfillmentRef().isBlank()) {
            params.put("warehouseId", confirmation.platformFulfillmentRef());
        }
        params.put("carrierId", confirmation.carrierName());
        params.put("trackingNumber", confirmation.trackingNo());
        call("bg.logistics.shipment.v2.confirm", accessToken, params);
    }

    // ------------------------------------------------------------ 签名与调用

    /**
     * 每请求签名（转述未核实）：plain = app_secret + 参数按 key
     * 升序 k+v 拼接（sign 除外，含公共参数与业务参数）+
     * app_secret，MD5 大写 hex。官方仅实证 sign 公共参数存在，
     * 算法与拼接口径待 Partner Platform 复核。
     */
    static String sign(String secret, Map<String, String> params) {
        StringBuilder plain = new StringBuilder(secret);
        new TreeMap<>(params).forEach((k, v) -> {
            if (!"sign".equals(k)) {
                plain.append(k).append(v);
            }
        });
        plain.append(secret);
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(plain.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(digest);
        } catch (Exception e) {
            throw new TemuTransport.TemuApiException("签名计算失败: " + e.getMessage());
        }
    }

    /**
     * router 调用：公共参数（type/app_key/access_token/timestamp/
     * sign，官方方法页实证形态）+ 业务参数同体 POST 区域 router。
     * accessToken 为 null 时不带 access_token（换 token 方法）。
     */
    private JsonNode call(String type, String accessToken,
                          Map<String, Object> businessParams) {
        requireConfigured();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("app_key", appKey);
        if (accessToken != null) {
            body.put("access_token", accessToken);
        }
        body.put("timestamp", Instant.now().getEpochSecond());
        body.putAll(businessParams);
        Map<String, String> signParams = new TreeMap<>();
        body.forEach((k, v) -> signParams.put(k, String.valueOf(v)));
        body.put("sign", sign(appSecret, signParams));
        String response = transport.request(routerHost + "/openapi/router",
                writeJson(body));
        return resultNode(response, type);
    }

    /**
     * 响应信封（形态转述未核实）：success/errorCode/errorMsg/result；
     * errorCode 0 或 1000000 视为成功，其余明示抛出不吞。
     */
    private JsonNode resultNode(String response, String type) {
        try {
            JsonNode root = mapper.readTree(response);
            // 深挖二十一轮信封 fail-closed：success/errorCode 缺省此前
            // 按成功处理（{} 即成功空页），现缺失即信封异常明示抛错
            if (!root.path("success").isBoolean()
                    || !root.path("errorCode").isNumber()) {
                throw new TemuTransport.TemuApiException("Temu " + type
                        + " 响应信封缺 success/errorCode，拒绝假成功: "
                        + truncate(response));
            }
            long errorCode = root.path("errorCode").asLong(0);
            boolean success = root.path("success").asBoolean(true);
            if (!success || (errorCode != 0 && errorCode != 1000000)) {
                throw new TemuTransport.TemuApiException("Temu " + type
                        + " 业务错误 errorCode=" + errorCode + " errorMsg="
                        + firstText(root, "errorMsg", "error_msg")
                        + "，响应: " + truncate(response));
            }
            JsonNode result = root.path("result");
            if (!result.isObject()) {
                throw new TemuTransport.TemuApiException("Temu " + type
                        + " 响应信封缺 result 容器，拒绝假成功: "
                        + truncate(response));
            }
            return result;
        } catch (TemuTransport.TemuApiException e) {
            throw e;
        } catch (Exception e) {
            throw new TemuTransport.TemuApiException(
                    "Temu " + type + " 响应解析失败: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 解析

    private PlatformCanonical.PlatformOrderRecord parseOrder(JsonNode node) {
        String status = firstText(node, "orderStatus", "parentOrderStatus");
        String mode = firstText(node, "fulfillmentMode", "orderType");
        boolean fullManaged = mode != null
                && mode.toUpperCase().contains("FULL_MANAGED");
        // 状态口径（转述，未核实）：PENDING_SHIPMENT/UNSHIPPED 待
        // 发货可履约；其余（已发货/已取消/已完成）硬排除。
        // rawStatus 原样留痕，状态码形态待登录态复核。
        boolean fulfillable = !fullManaged
                && ("PENDING_SHIPMENT".equals(status) || "UNSHIPPED".equals(status));
        boolean cancelled = status != null && status.toUpperCase().contains("CANCEL");
        if (cancelled) {
            fulfillable = false;
        }
        String excludeReason = fulfillable ? null
                : cancelled ? "订单已取消，硬排除不进池"
                        : fullManaged ? "全托管平台仓单由 Temu 履约，硬排除不进池"
                                : "状态 " + status + " 非待发货，硬排除不进池";
        List<PlatformCanonical.PlatformOrderLine> lines = new ArrayList<>();
        BigDecimal declared = null;
        String currency = null;
        for (JsonNode li : node.path("orderList")) {
            int qty = li.path("quantity").asInt(0);
            // 金额形态转述未核实：unitPrice 暂按最小货币单位（分）
            // 换算，复核后对齐；缺失不伪造
            BigDecimal unitPrice = null;
            if (li.hasNonNull("unitPrice")) {
                unitPrice = new BigDecimal(li.path("unitPrice").asText())
                        .movePointLeft(2);
                declared = declared == null
                        ? unitPrice.multiply(BigDecimal.valueOf(qty))
                        : declared.add(unitPrice.multiply(BigDecimal.valueOf(qty)));
            }
            currency = firstText(li, "currency");
            lines.add(new PlatformCanonical.PlatformOrderLine(
                    firstText(li, "orderSn"),
                    firstText(li, "extCode", "skuExtCode"), qty,
                    firstText(li, "goodsName"), unitPrice));
        }
        Map<String, String> extAttrs = new LinkedHashMap<>();
        // 地址单独接口 + 解密 + 地址权限（转述）：未核实前不调用、
        // 不伪造，明示留痕不丢单（同 Amazon PII 口径）
        extAttrs.put("address", "SHIPPING_INFO_PERMISSION_REQUIRED");
        if (mode != null) {
            extAttrs.put("fulfillmentMode", mode);
        }
        String parentSn = firstText(node, "parentOrderSn", "parent_order_sn");
        return new PlatformCanonical.PlatformOrderRecord(
                parentSn, parentSn, status,
                fulfillable, cancelled, excludeReason, null, null,
                null, null, null, null, null, null,
                declared, currency,
                epochFlexible(node, "createTime", "createdAt"),
                epochFlexible(node, "updateTime", "updatedAt"),
                lines, extAttrs);
    }

    private void requireConfigured() {
        if (appKey == null || appKey.isBlank()
                || appSecret == null || appSecret.isBlank()) {
            throw new PlatformCanonical.PlatformNotConfiguredException(
                    "Temu 应用凭证未配置（FLEEX_TEMU_APP_KEY/APP_SECRET），"
                            + "完成 Partner Platform 申请（含安全问卷/IP 白名单）"
                            + "后注入，未联通不冒充已联通");
        }
    }

    private String writeJson(Object body) {
        try {
            return mapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new TemuTransport.TemuApiException("请求构造失败: " + e.getMessage());
        }
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            JsonNode v = node.path(field);
            if (!v.isMissingNode() && !v.isNull()) {
                return v.asText();
            }
        }
        return null;
    }

    /** epoch 秒/毫秒兼容（字段形态转述未核实）：>10 位按毫秒。 */
    private static Instant epochFlexible(JsonNode node, String... fields) {
        for (String field : fields) {
            long v = node.path(field).asLong(0);
            if (v > 0) {
                return v > 9_999_999_999L
                        ? Instant.ofEpochMilli(v) : Instant.ofEpochSecond(v);
            }
        }
        return null;
    }

    private static String truncate(String s) {
        return s == null ? "" : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
