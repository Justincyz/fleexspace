package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * 对接连接（架构设计 §1.4）：一个连接实例 = 一个适配器 + 一组凭证 + 一组配对 + 能力集声明。
 * 一期形态：客户 × 来源系统 × 仓库范围的 ERP 推单连接（Justin 定案③：运营审核开通发凭证，
 * 不自助注册）。sourceSystemCode 是自由编码（客户所用 ERP 的标识数据），不是厂商枚举——
 * 核心不认识厂商（总纲 1），具体厂商适配器二期起在 fleex-integration-adapters 逐个加。
 *
 * <p>凭证：appKey 明文标识；secret 只以 AES-GCM 密文落库（CredentialCipher），
 * 明文仅在开通/轮换响应中出现一次，页面永不回显（§2.9）。回调签名密钥同口径。
 */
@Entity
@Table(name = "int_connection",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_int_connection_app_key",
                        columnNames = {"tenant_id", "app_key"}),
                @UniqueConstraint(name = "uq_int_connection_customer_source",
                        columnNames = {"tenant_id", "customer_id", "source_system_code", "environment"})
        })
public class IntegrationConnection extends BaseEntity {

    public enum Status {
        /** 待运营审核（定案③：审核开通后才发凭证） */
        PENDING_REVIEW,
        ACTIVE,
        /** 暂停：拒绝新推单，存量单据/回传照常 */
        SUSPENDED,
        /** 停用终态：凭证失效，存量可查可举证（§1.5 下线可逆） */
        DISABLED
    }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    /** 来源系统编码（自由编码数据，如客户 ERP 标识；非厂商枚举）。 */
    @Column(name = "source_system_code", nullable = false, length = 64)
    private String sourceSystemCode;

    @Column(name = "adapter_id", nullable = false, length = 64)
    private String adapterId = "erp-push-inbound";

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private IntegrationCanonical.AdapterRole role = IntegrationCanonical.AdapterRole.SOURCE;

    @Enumerated(EnumType.STRING)
    @Column(name = "auth_type", nullable = false, length = 32)
    private IntegrationCanonical.AuthType authType = IntegrationCanonical.AuthType.ISSUED_KEY;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private IntegrationCanonical.Environment environment = IntegrationCanonical.Environment.PRODUCTION;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status = Status.PENDING_REVIEW;

    /** 定位双模式结构位（§3.1）：一期恒 PLATFORM_SETTLED。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "settlement_mode", nullable = false, length = 24)
    private IntegrationCanonical.SettlementMode settlementMode =
            IntegrationCanonical.SettlementMode.PLATFORM_SETTLED;

    @Column(name = "app_key", length = 64)
    private String appKey;

    /** secret 的 AES-GCM 密文（base64），永不回显明文。 */
    @Column(name = "secret_cipher", length = 512)
    private String secretCipher;

    /** 状态/跟踪号回传回调地址（对方端点未定可空：回传走状态回查拉取，不伪造已对接）。 */
    @Column(name = "callback_url", length = 512)
    private String callbackUrl;

    @Column(name = "callback_secret_cipher", length = 512)
    private String callbackSecretCipher;

    /**
     * 规则可配直通（定案①）：true 时推单进池后自动放行转出库；
     * false 时停待放行等运营/规则放行。直通不绕过 SKU 审核挂起与提交校验。
     */
    @Column(name = "direct_release", nullable = false)
    private boolean directRelease = false;

    /** 能力矩阵声明 JSON（§1.4），开通时按适配器能力集落值，可运营调整。 */
    @Column(name = "capability_json", length = 2048)
    private String capabilityJson;

    @Column(name = "approved_by", length = 64)
    private String approvedBy;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(length = 512)
    private String remark;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public String getSourceSystemCode() { return sourceSystemCode; }
    public void setSourceSystemCode(String v) { this.sourceSystemCode = v; }
    public String getAdapterId() { return adapterId; }
    public void setAdapterId(String v) { this.adapterId = v; }
    public IntegrationCanonical.AdapterRole getRole() { return role; }
    public void setRole(IntegrationCanonical.AdapterRole v) { this.role = v; }
    public IntegrationCanonical.AuthType getAuthType() { return authType; }
    public void setAuthType(IntegrationCanonical.AuthType v) { this.authType = v; }
    public IntegrationCanonical.Environment getEnvironment() { return environment; }
    public void setEnvironment(IntegrationCanonical.Environment v) { this.environment = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public IntegrationCanonical.SettlementMode getSettlementMode() { return settlementMode; }
    public void setSettlementMode(IntegrationCanonical.SettlementMode v) { this.settlementMode = v; }
    public String getAppKey() { return appKey; }
    public void setAppKey(String v) { this.appKey = v; }
    public String getSecretCipher() { return secretCipher; }
    public void setSecretCipher(String v) { this.secretCipher = v; }
    public String getCallbackUrl() { return callbackUrl; }
    public void setCallbackUrl(String v) { this.callbackUrl = v; }
    public String getCallbackSecretCipher() { return callbackSecretCipher; }
    public void setCallbackSecretCipher(String v) { this.callbackSecretCipher = v; }
    public boolean isDirectRelease() { return directRelease; }
    public void setDirectRelease(boolean v) { this.directRelease = v; }
    public String getCapabilityJson() { return capabilityJson; }
    public void setCapabilityJson(String v) { this.capabilityJson = v; }
    public String getApprovedBy() { return approvedBy; }
    public void setApprovedBy(String v) { this.approvedBy = v; }
    public Instant getApprovedAt() { return approvedAt; }
    public void setApprovedAt(Instant v) { this.approvedAt = v; }
    public String getRemark() { return remark; }
    public void setRemark(String v) { this.remark = v; }
}
