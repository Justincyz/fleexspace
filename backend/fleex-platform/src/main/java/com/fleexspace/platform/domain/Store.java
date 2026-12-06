package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 店铺主数据（规格 §4.5 / TC-WP02-010）：
 * shop_code★ 创建后不可改（实体 updatable=false + 服务层硬校验双锚）；
 * 平台特有信息（Amazon 区域、Shopify 二级域名/店铺链接、Temu 站点、授权到期时间等）一律入 ext_attrs；
 * 凭证本体只存加密保险库，实体只留 credential_ref —— 本实体根本没有密钥明文字段，
 * 任何页面/接口无从回显明文（裁决 3 原则②，结构性保证而非约定）。
 */
@Entity
@Table(name = "platform_store",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "customer_id", "source_code", "shop_code"}))
public class Store extends BaseEntity {

    public enum AuthStatus { UNAUTHORIZED, AUTHORIZED, EXPIRED }
    public enum SyncStatus { ENABLED, PAUSED }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    /** → SourcePlatform.code（统一维度） */
    @Column(name = "source_code", nullable = false, length = 64)
    private String sourceCode;

    /** 店铺代码★：数字/字母，创建后不可改 */
    @Column(name = "shop_code", nullable = false, length = 64, updatable = false)
    private String shopCode;

    @Column(nullable = false, length = 256)
    private String name;

    @Column(name = "site_region", length = 64)
    private String siteRegion;

    @Enumerated(EnumType.STRING)
    @Column(name = "auth_status", nullable = false, length = 16)
    private AuthStatus authStatus = AuthStatus.UNAUTHORIZED;

    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false, length = 16)
    private SyncStatus syncStatus = SyncStatus.ENABLED;

    /** 授权连接标识：令牌挂连接、业务挂店铺（规格 §4.5） */
    @Column(name = "connection_id", length = 64)
    private String connectionId;

    /** 加密保险库引用：只存引用，永不存凭证本体 */
    @Column(name = "credential_ref", length = 256)
    private String credentialRef;

    /**
     * 平台特有字段扩展组（JSONB）：授权到期时间、店铺类型、二级域名、卖家标识组、店铺仓库代码等。
     * 用 Hibernate 原生 JSON 类型码绑定（SqlTypes.JSON）：AttributeConverter 产出的 String 会被按
     * VARCHAR 绑定，PG 拒绝写入 jsonb 列（实测报错），故不用 @Convert 路线。
     */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name = "ext_attrs", columnDefinition = "jsonb")
    private Map<String, String> extAttrs = new LinkedHashMap<>();

    @Column(name = "inventory_sync_enabled", nullable = false)
    private boolean inventorySyncEnabled = false;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getSourceCode() { return sourceCode; }
    public void setSourceCode(String sourceCode) { this.sourceCode = sourceCode; }
    public String getShopCode() { return shopCode; }
    public void setShopCode(String shopCode) { this.shopCode = shopCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getSiteRegion() { return siteRegion; }
    public void setSiteRegion(String siteRegion) { this.siteRegion = siteRegion; }
    public AuthStatus getAuthStatus() { return authStatus; }
    public void setAuthStatus(AuthStatus authStatus) { this.authStatus = authStatus; }
    public SyncStatus getSyncStatus() { return syncStatus; }
    public void setSyncStatus(SyncStatus syncStatus) { this.syncStatus = syncStatus; }
    public String getConnectionId() { return connectionId; }
    public void setConnectionId(String connectionId) { this.connectionId = connectionId; }
    public String getCredentialRef() { return credentialRef; }
    public void setCredentialRef(String credentialRef) { this.credentialRef = credentialRef; }
    public Map<String, String> getExtAttrs() { return extAttrs; }
    public void setExtAttrs(Map<String, String> extAttrs) { this.extAttrs = extAttrs; }
    public boolean isInventorySyncEnabled() { return inventorySyncEnabled; }
    public void setInventorySyncEnabled(boolean v) { this.inventorySyncEnabled = v; }
}
