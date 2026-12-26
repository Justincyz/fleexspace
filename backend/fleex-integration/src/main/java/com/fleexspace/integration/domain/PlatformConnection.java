package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * 平台连接（D0017 B2 / 规格 §11.1.2–11.1.3）：平台 × 店铺授权状态机。
 * 令牌挂连接、业务挂店铺：本表持有 OAuth 令牌组（AES-GCM 密文，永不回显），
 * 店铺主数据在 platform_store（store_id 可空关联）；订单摄入复用对接一期
 * 订单池——每店一条 backing IntegrationConnection（authType=OAUTH、
 * sourceSystemCode=平台:店铺），配对/inbox/outbox/异常队列全部同管道，
 * 不另起炉灶。平台应用凭证（client_id/secret）属 OMP 租户层配置，
 * 不落本表、不下放客户（规格 §11.1.1.3）。
 */
@Entity
@Table(name = "int_platform_connection",
        // 深挖三十一轮：店铺全局唯一（去 customer_id）——webhook/OAuth
        // 按（平台,店铺）全局路由，跨客户同店登记串店；应用层查重
        // （§149）+ DB 唯一兜底，迁移草案待 Infra 定版
        uniqueConstraints = @UniqueConstraint(name = "uq_int_platform_conn_shop",
                columnNames = {"tenant_id", "platform_code", "shop_code"}))
public class PlatformConnection extends BaseEntity {

    public enum Status {
        /** 已登记未授权 */ PENDING_AUTHORIZATION,
        /** 已发起授权跳转，待回调 */ AUTHORIZING,
        /** 已授权，同步可运行 */ AUTHORIZED,
        /** 令牌失效/刷新失败：停新同步，已生成单据不受影响 */ AUTH_EXPIRED,
        /** 运营暂停同步 */ SUSPENDED,
        /** 解绑/停用终态：令牌已清除，存量可查 */ DISABLED
    }

    /**
     * 接入方式（连接级二选一、并存于同一状态机）：
     * OAUTH = 我方应用授权码流程（public/custom distribution）；
     * CUSTOM_TOKEN = 客户在自己店铺建 custom app 交付 Admin API
     * access token 录入（Justin 2026-12-15 定案：不是 public app，
     * 只取客户发货信息）。custom token 无 refresh、不过期口径，
     * webhook 以客户 app secret 验签（密文随连接存）。
     */
    public enum AuthMethod { OAUTH, CUSTOM_TOKEN }

    /** 库存同步方式（规格 §11.1.6.1：固定比例/固定值）。 */
    public enum InventoryMode { RATIO, FIXED }

    /** 临界库存兜底动作（规格 §11.1.6.1 三选）。 */
    public enum ThresholdAction { SKIP, SYNC_SYSTEM, SYNC_FIXED }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "platform_code", nullable = false, length = 64)
    private String platformCode;

    /** 店铺标识（Shopify 为 myshopify 域名；创建后不可改口径同店铺代码）。 */
    @Column(name = "shop_code", nullable = false, length = 256)
    private String shopCode;

    @Column(name = "shop_name", length = 256)
    private String shopName;

    /** platform_store.id 可空关联（店铺主数据先行或后补均可）。 */
    @Column(name = "store_id")
    private Long storeId;

    /** backing 对接连接（订单池管道身份），登记时创建。 */
    @Column(name = "integration_connection_id")
    private Long integrationConnectionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status = Status.PENDING_AUTHORIZATION;

    @Enumerated(EnumType.STRING)
    @Column(name = "auth_method", nullable = false, length = 16)
    private AuthMethod authMethod = AuthMethod.OAUTH;

    /** custom app webhook 验签 secret（AES-GCM 密文，永不回显；OAuth 路径为空）。 */
    @Column(name = "webhook_secret_cipher", length = 2048)
    private String webhookSecretCipher;

    @Column(length = 1024)
    private String scopes;

    @Column(name = "access_token_cipher", length = 2048)
    private String accessTokenCipher;

    @Column(name = "refresh_token_cipher", length = 2048)
    private String refreshTokenCipher;

    @Column(name = "token_expires_at")
    private Instant tokenExpiresAt;

    @Column(name = "refresh_expires_at")
    private Instant refreshExpiresAt;

    @Column(name = "authorized_at")
    private Instant authorizedAt;

    /** OAuth state 哈希（明文不落库）与过期时刻，回调校验后即清。 */
    @Column(name = "oauth_state_hash", length = 64)
    private String oauthStateHash;

    @Column(name = "oauth_state_expires_at")
    private Instant oauthStateExpiresAt;

    /** 订单拉取水位（平台更新时间口径；首次授权窗口见规格 §11.1.4.1）。 */
    @Column(name = "order_watermark")
    private Instant orderWatermark;

    @Column(name = "last_inventory_sync_at")
    private Instant lastInventorySyncAt;

    @Column(name = "inventory_sync_enabled", nullable = false)
    private boolean inventorySyncEnabled = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "inventory_mode", nullable = false, length = 16)
    private InventoryMode inventoryMode = InventoryMode.RATIO;

    /** 同步比例百分比（默认 100，向下取整，规格 §11.1.6.1）。 */
    @Column(name = "sync_ratio_percent", nullable = false)
    private int syncRatioPercent = 100;

    @Column(name = "fixed_qty", nullable = false)
    private int fixedQty = 0;

    @Column(name = "threshold_qty", nullable = false)
    private int thresholdQty = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "threshold_action", nullable = false, length = 16)
    private ThresholdAction thresholdAction = ThresholdAction.SYNC_SYSTEM;

    /** 平台订单默认物流渠道编码（订单池渠道配对缺失时的落点配置，可空）。 */
    @Column(name = "default_channel_code", length = 64)
    private String defaultChannelCode;

    /** 平台特有扩展属性 JSON 文本（不写死表结构，规格 §4.5 裁决 3）。 */
    @Column(name = "ext_attrs_json", length = 4096)
    private String extAttrsJson;

    @Column(length = 512)
    private String remark;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public String getPlatformCode() { return platformCode; }
    public void setPlatformCode(String v) { this.platformCode = v; }
    public String getShopCode() { return shopCode; }
    public void setShopCode(String v) { this.shopCode = v; }
    public String getShopName() { return shopName; }
    public void setShopName(String v) { this.shopName = v; }
    public Long getStoreId() { return storeId; }
    public void setStoreId(Long v) { this.storeId = v; }
    public Long getIntegrationConnectionId() { return integrationConnectionId; }
    public void setIntegrationConnectionId(Long v) { this.integrationConnectionId = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public AuthMethod getAuthMethod() { return authMethod; }
    public void setAuthMethod(AuthMethod v) { this.authMethod = v; }
    public String getWebhookSecretCipher() { return webhookSecretCipher; }
    public void setWebhookSecretCipher(String v) { this.webhookSecretCipher = v; }
    public String getScopes() { return scopes; }
    public void setScopes(String v) { this.scopes = v; }
    public String getAccessTokenCipher() { return accessTokenCipher; }
    public void setAccessTokenCipher(String v) { this.accessTokenCipher = v; }
    public String getRefreshTokenCipher() { return refreshTokenCipher; }
    public void setRefreshTokenCipher(String v) { this.refreshTokenCipher = v; }
    public Instant getTokenExpiresAt() { return tokenExpiresAt; }
    public void setTokenExpiresAt(Instant v) { this.tokenExpiresAt = v; }
    public Instant getRefreshExpiresAt() { return refreshExpiresAt; }
    public void setRefreshExpiresAt(Instant v) { this.refreshExpiresAt = v; }
    public Instant getAuthorizedAt() { return authorizedAt; }
    public void setAuthorizedAt(Instant v) { this.authorizedAt = v; }
    public String getOauthStateHash() { return oauthStateHash; }
    public void setOauthStateHash(String v) { this.oauthStateHash = v; }
    public Instant getOauthStateExpiresAt() { return oauthStateExpiresAt; }
    public void setOauthStateExpiresAt(Instant v) { this.oauthStateExpiresAt = v; }
    public Instant getOrderWatermark() { return orderWatermark; }
    public void setOrderWatermark(Instant v) { this.orderWatermark = v; }
    public Instant getLastInventorySyncAt() { return lastInventorySyncAt; }
    public void setLastInventorySyncAt(Instant v) { this.lastInventorySyncAt = v; }
    public boolean isInventorySyncEnabled() { return inventorySyncEnabled; }
    public void setInventorySyncEnabled(boolean v) { this.inventorySyncEnabled = v; }
    public InventoryMode getInventoryMode() { return inventoryMode; }
    public void setInventoryMode(InventoryMode v) { this.inventoryMode = v; }
    public int getSyncRatioPercent() { return syncRatioPercent; }
    public void setSyncRatioPercent(int v) { this.syncRatioPercent = v; }
    public int getFixedQty() { return fixedQty; }
    public void setFixedQty(int v) { this.fixedQty = v; }
    public int getThresholdQty() { return thresholdQty; }
    public void setThresholdQty(int v) { this.thresholdQty = v; }
    public ThresholdAction getThresholdAction() { return thresholdAction; }
    public void setThresholdAction(ThresholdAction v) { this.thresholdAction = v; }
    public String getDefaultChannelCode() { return defaultChannelCode; }
    public void setDefaultChannelCode(String v) { this.defaultChannelCode = v; }
    public String getExtAttrsJson() { return extAttrsJson; }
    public void setExtAttrsJson(String v) { this.extAttrsJson = v; }
    public String getRemark() { return remark; }
    public void setRemark(String v) { this.remark = v; }
}
