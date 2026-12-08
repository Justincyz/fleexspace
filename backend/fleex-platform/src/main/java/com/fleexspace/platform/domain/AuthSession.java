package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * REST 令牌会话（安全轮 2026-12-07）：三端统一的不透明服务端会话令牌底座。
 * 与 {@link OmsSession} 同族（服务端会话、active 失效位、停用即时失效），但令牌只存
 * SHA-256 哈希（token_hash），明文仅在签发响应中出现一次，落库/日志均不留明文。
 * 不用 JWT：OMS 的 SSO 互斥、账号/客户停用即时踢下线都要求服务端可即时吊销的会话。
 */
@Entity
@Table(name = "platform_auth_session")
public class AuthSession extends BaseEntity {

    public enum PrincipalType { EMPLOYEE, OMS_ACCOUNT }

    /** 签发端：员工令牌在 OMP/WMS 两端通用（同一员工账号体系），OMS 令牌仅 OMS 端。 */
    public enum ClientEnd { OMP, WMS, OMS }

    @Column(name = "token_hash", nullable = false, length = 64, unique = true)
    private String tokenHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "principal_type", nullable = false, length = 16)
    private PrincipalType principalType;

    @Column(name = "principal_id", nullable = false)
    private Long principalId;

    /** 主体账号名快照（解析时回显/审计用；权威身份仍以 principal_id 复查为准） */
    @Column(nullable = false, length = 64)
    private String account;

    /** OMS 主体的归属客户；员工主体为空 */
    @Column(name = "customer_id")
    private Long customerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "client_end", nullable = false, length = 8)
    private ClientEnd clientEnd;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "device_id", length = 128)
    private String deviceId;

    public String getTokenHash() { return tokenHash; }
    public void setTokenHash(String tokenHash) { this.tokenHash = tokenHash; }
    public PrincipalType getPrincipalType() { return principalType; }
    public void setPrincipalType(PrincipalType principalType) { this.principalType = principalType; }
    public Long getPrincipalId() { return principalId; }
    public void setPrincipalId(Long principalId) { this.principalId = principalId; }
    public String getAccount() { return account; }
    public void setAccount(String account) { this.account = account; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public ClientEnd getClientEnd() { return clientEnd; }
    public void setClientEnd(ClientEnd clientEnd) { this.clientEnd = clientEnd; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public String getDeviceId() { return deviceId; }
    public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
}
