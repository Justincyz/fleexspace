package com.fleexspace.integration.canonical;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 平台层 canonical 模型与适配器 SPI（D0017 B2 / 规格 §11.1.1）：
 * 通用层只认内部标准对象与标准接口，平台差异全部收进各平台适配器
 * （fleex-integration-adapters，按 Justin 2026-12-15 排期 Shopify 首发，
 * 其后 TikTok → eBay → Amazon → Walmart → Temu → Shopline）。
 * 本文件只出现标准词汇，不出现任何平台字段名/状态名/签名算法。
 */
public final class PlatformCanonical {

    private PlatformCanonical() {
    }

    /** 平台店铺引用：平台编码为数据（shopify/tiktok_shop/…），非核心枚举。 */
    public record ShopRef(String platformCode, String shopCode, String shopName) {
    }

    /** OAuth 令牌组（明文只在内存与保险库接口间流转，落库必经 CredentialCipher）。 */
    public record OAuthTokens(String accessToken, String refreshToken,
                              Instant accessExpiresAt, Instant refreshExpiresAt,
                              String scopes) {
    }

    /**
     * 平台应用凭证未配置（开发者申请未完成/环境变量未注入）：适配器明示拒绝，
     * 由全局异常处理映射为业务错误 PLATFORM_NOT_CONFIGURED（非 500），
     * 文案带注入指引，不冒充已联通。
     */
    public static class PlatformNotConfiguredException extends RuntimeException {
        public PlatformNotConfiguredException(String message) {
            super(message);
        }
    }

    /** 授权发起结果：跳转 URL + state（明文仅回发起方，落库只存哈希）。 */
    public record AuthorizationStart(String authorizeUrl, String state, Instant stateExpiresAt) {
    }

    /**
     * custom app token 连通性校验回读的店铺档案（Justin 2026-12-15
     * 定案：不是 public app，只取客户平台发货信息——客户在自己店铺
     * 建 custom app 后交付 Admin API access token，我方录入校验）。
     * scopes 为 token 实际授予范围（逗号分隔，可空）。
     */
    public record ShopProfile(String shopCode, String shopName, String currencyCode,
                              String scopes) {
    }

    /** 标准订单行：卖家 SKU 为 join key（规格 §11.1.1.1）。 */
    public record PlatformOrderLine(String externalLineId, String externalSku, int qty,
                                    String declaredName, BigDecimal declaredUnitPrice) {
    }

    /**
     * 标准平台订单：平台单号 + 原始状态留痕 + 「该发货」布尔 + 分配位置。
     * fulfillable=false 表示平台仓单/分配给他人位置（规格 §11.1.4.3 硬排除，
     * 不进订单池、不进拣货队列）；rawStatus 原样留痕，映射不到不丢单。
     * cancelled（深挖二十一轮整包 A）区别于一般 !fulfillable：平台已取消
     * 须传播到存量池单（未放行取消、已放行绑异常队列），新单不进池。
     */
    public record PlatformOrderRecord(
            String platformOrderId, String platformOrderNo, String rawStatus,
            boolean fulfillable, boolean cancelled, String excludeReason,
            String platformLocationId, String platformFulfillmentRef,
            String recipientName, String recipientCountry, String recipientState,
            String recipientCity, String recipientAddress, String recipientZip,
            BigDecimal declaredAmount, String declaredCurrency,
            Instant platformCreatedAt, Instant platformUpdatedAt,
            List<PlatformOrderLine> lines, Map<String, String> extAttrs) {
    }

    /** 订单拉取一页：游标分页 + 水位（本页最大平台更新时间）。 */
    public record OrderPullPage(List<PlatformOrderRecord> orders, String nextCursor,
                                Instant watermark) {
    }

    /** 标准库存回写指令：绝对量设置（规格 §11.1.6.3 六平台同为绝对量语义）。 */
    public record InventoryLevelCommand(String platformSku, String platformInventoryItemId,
                                        String platformLocationId, int absoluteQty) {
    }

    /** 标准发货确认（面单购买与发货确认拆分，调研结论 5：本接口只回传 tracking）。 */
    public record ShipmentConfirmation(String platformOrderId, String platformFulfillmentRef,
                                       String carrierName, String trackingNo,
                                       boolean notifyCustomer,
                                       List<PlatformOrderLine> lines) {
    }

    /** 标准 webhook 事件：事件 id 幂等、原始载荷落 inbox（调研共识）。 */
    public record WebhookEvent(String platformCode, String shopCode, String topic,
                               String eventId, String rawBody) {
    }

    /**
     * webhook 信封：店铺/主题/事件 id/签名。多数平台置于请求头
     * （通用层标准头组），个别平台置于载荷体与 Authorization 头
     * （TikTok Shop，第三方转述未核实）——由适配器解析，通用层
     * 只认本标准对象，不出现平台字段名。
     */
    public record WebhookEnvelope(String shopCode, String topic, String eventId,
                                  String signature) {
    }

    /** 平台适配器总接口：三类能力 + OAuth + webhook 验签，按平台逐个实现。 */
    public interface PlatformAdapter extends IntegrationCanonical.SourceAdapter {
        /** 平台编码（数据值，如 shopify），与 SourcePlatform.code 对齐。 */
        String platformCode();

        @Override
        default String adapterId() {
            return platformCode() + "-source";
        }

        /** 构造授权跳转 URL（state 由通用层生成并落哈希）。 */
        String buildAuthorizeUrl(ShopRef shop, String state);

        /** 授权码换令牌组。 */
        OAuthTokens exchangeCode(ShopRef shop, String code);

        /** 刷新令牌组（轮换型平台须原子替换整对，规格 §11.1.2.3）。 */
        OAuthTokens refreshTokens(ShopRef shop, String refreshToken);

        /** 是否支持 custom app token 录入接入（与 OAuth 并存，连接级二选一）。 */
        default boolean supportsCustomToken() {
            return false;
        }

        /**
         * custom app token 连通性校验：以 token 回读店铺档案并核对
         * 店铺标识一致；失败抛异常明示原因，通用层不落库不授权。
         */
        default ShopProfile verifyCustomToken(ShopRef shop, String accessToken) {
            throw new UnsupportedOperationException(
                    platformCode() + " 不支持 custom app token 接入");
        }

        /** webhook 签名校验（算法在适配器内，通用层只看布尔）。 */
        boolean verifyWebhook(String shopCode, String topic, String signature, String rawBody);

        /**
         * 以连接级 webhook secret 验签（custom app 的 app secret 随店
         * 不同，密文存连接）；缺省回落全局验签口径。
         */
        default boolean verifyWebhookWithSecret(String secret, String shopCode, String topic,
                                                String signature, String rawBody) {
            return verifyWebhook(shopCode, topic, signature, rawBody);
        }

        /**
         * 解析 webhook 信封（店铺/主题/事件 id/签名）：缺省返回 null，
         * 通用层走标准头组；信封不在标准头的平台在此解析载荷体。
         */
        default WebhookEnvelope parseWebhookEnvelope(Map<String, String> headers,
                                                     String rawBody) {
            return null;
        }

        /** 解析订单类 webhook 载荷为标准订单；非订单主题返回 null。 */
        PlatformOrderRecord parseWebhookOrder(String topic, String rawBody);

        /** 是否解绑/卸载事件（令牌清除触发，规格 §11.1.2.3）。 */
        boolean isDeauthorizationEvent(String topic);

        /** 按水位拉取订单一页（轮询对账兜底通道）。 */
        OrderPullPage pullOrders(ShopRef shop, String accessToken, Instant sinceWatermark,
                                 String cursor);

        /** 库存绝对量回写。 */
        void setStock(ShopRef shop, String accessToken, InventoryLevelCommand command);

        /** 发货确认 + tracking 回传。 */
        void confirmShipment(ShopRef shop, String accessToken, ShipmentConfirmation confirmation);
    }

    /** 平台渠道能力声明（连接开通时落能力矩阵）。 */
    public static IntegrationCanonical.CapabilityMatrix platformChannel() {
        return new IntegrationCanonical.CapabilityMatrix(
                Set.of("OUTBOUND_ORDER"),
                false, true, false, true,
                "ABSOLUTE_SET_EVENT_AND_RECONCILE",
                "FEE_DETAIL_CALLBACK",
                true, true, 600);
    }
}
