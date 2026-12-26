package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 二次验证挑战（规格 §8.3）：新设备登录在密码校验通过后发起。
 * 验证码只存哈希（BCrypt），一次性使用，10 分钟过期。
 * 通道 SMS / EMAIL 按客户设置而异；子账号无独立手机号时投递目标回落主账号（见 OmsAccountService）。
 */
@Entity
@Table(name = "oms_verification_challenge")
public class VerificationChallenge extends BaseEntity {

    public enum Channel { SMS, EMAIL }

    public enum Status { PENDING, USED, EXPIRED }

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "device_id", length = 128)
    private String deviceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private Channel channel;

    /** 实际投递目标（手机号或邮箱，已按投递路由解析） */
    @Column(length = 128)
    private String target;

    @Column(name = "code_hash", nullable = false, length = 100)
    private String codeHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** 错码累计次数（深挖二十九轮）：达 5 次置 EXPIRED，防在线爆破 6 位码。 */
    @Column(name = "attempt_count", nullable = false)
    private int attemptCount = 0;

    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public String getDeviceId() { return deviceId; }
    public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
    public Channel getChannel() { return channel; }
    public void setChannel(Channel channel) { this.channel = channel; }
    public String getTarget() { return target; }
    public void setTarget(String target) { this.target = target; }
    public String getCodeHash() { return codeHash; }
    public void setCodeHash(String codeHash) { this.codeHash = codeHash; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public int getAttemptCount() { return attemptCount; }
    public void setAttemptCount(int attemptCount) { this.attemptCount = attemptCount; }
}
