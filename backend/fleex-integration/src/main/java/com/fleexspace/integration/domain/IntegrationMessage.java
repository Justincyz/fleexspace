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
 * inbox/outbox 交互记录（总纲 2：一切跨界皆事件、皆留痕）。
 * 入站摄入与出站回传共用一张表、方向区分；dedupKey 唯一约束是幂等最终防线（§2.1）。
 * 出站重试分类退避、死信绑责任人出清（§2.3）；对方端点未配置时停 WAITING_ENDPOINT，
 * 不伪造已对接、不静默丢弃。
 */
@Entity
@Table(name = "int_message",
        uniqueConstraints = @UniqueConstraint(name = "uq_int_message_dedup",
                columnNames = {"tenant_id", "dedup_key"}))
public class IntegrationMessage extends BaseEntity {

    public enum Direction { INBOUND, OUTBOUND }

    public enum Status {
        /** 入站已接收待处理/处理中 */
        RECEIVED,
        /** 入站已处理（进池/拒绝均算处理完成，结果在 outcome） */
        PROCESSED,
        /** 出站待发送（含退避等待，nextRetryAt 到期可发） */
        PENDING,
        /** 出站认领发送中（深挖三十二轮：lease-CAS 认领置此态，
         * claimed_by/claimed_at/lease_until 记认领人/时刻/租约到期；
         * 租约过期未回写可被接管认领，运营视图与退避等待可区分） */
        SENDING,
        /** 出站已发送且对方 2xx 确认 */
        SENT,
        /** 对方回调端点未配置：等待配置，不重试不丢弃 */
        WAITING_ENDPOINT,
        /** 死信：超重试上限或不可重试类，绑责任人出清 */
        DEAD_LETTER,
        /** 人工确认放弃（出清动作留痕） */
        ABANDONED
    }

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Direction direction;

    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    /** 消息类型 = canonical 事件名或摄入动作名。 */
    @Column(name = "message_type", nullable = false, length = 48)
    private String messageType;

    /** 幂等键：入站 (connection, externalOrderNo)；出站 (poolDocNo, eventType, 序号)。 */
    @Column(name = "dedup_key", nullable = false, length = 256)
    private String dedupKey;

    @Column(name = "pool_entry_id")
    private Long poolEntryId;

    /** 预报池落点（盘点 A2；与订单池 pool_entry_id 分开，不混义）。 */
    @Column(name = "forecast_pool_entry_id")
    private Long forecastPoolEntryId;

    @Column(name = "external_ref", length = 128)
    private String externalRef;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status;

    @Column(length = 64)
    private String outcome;

    @Column(name = "payload_json", length = 8192)
    private String payloadJson;

    @Column(name = "payload_fingerprint", length = 64)
    private String payloadFingerprint;

    @Column(nullable = false)
    private int attempts = 0;

    @Column(name = "next_retry_at")
    private Instant nextRetryAt;

    @Column(name = "last_error", length = 1024)
    private String lastError;

    /** 死信责任人（运营对接岗，§2.3：死信不是垃圾桶）。 */
    @Column(name = "owner_account", length = 64)
    private String ownerAccount;

    @Column(name = "sent_at")
    private Instant sentAt;

    /** 认领人（SENDING 期有效，围栏回写/重放/放弃时清空）。 */
    @Column(name = "claimed_by", length = 64)
    private String claimedBy;

    /** 认领时刻（SENDING 期有效）。 */
    @Column(name = "claimed_at")
    private Instant claimedAt;

    /** 认领租约到期（SENDING 期有效；过期可接管，围栏以此比对）。 */
    @Column(name = "lease_until")
    private Instant leaseUntil;

    public Direction getDirection() { return direction; }
    public void setDirection(Direction v) { this.direction = v; }
    public Long getConnectionId() { return connectionId; }
    public void setConnectionId(Long v) { this.connectionId = v; }
    public String getMessageType() { return messageType; }
    public void setMessageType(String v) { this.messageType = v; }
    public String getDedupKey() { return dedupKey; }
    public void setDedupKey(String v) { this.dedupKey = v; }
    public Long getPoolEntryId() { return poolEntryId; }
    public void setPoolEntryId(Long v) { this.poolEntryId = v; }
    public Long getForecastPoolEntryId() { return forecastPoolEntryId; }
    public void setForecastPoolEntryId(Long v) { this.forecastPoolEntryId = v; }
    public String getExternalRef() { return externalRef; }
    public void setExternalRef(String v) { this.externalRef = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String v) { this.outcome = v; }
    public String getPayloadJson() { return payloadJson; }
    public void setPayloadJson(String v) { this.payloadJson = v; }
    public String getPayloadFingerprint() { return payloadFingerprint; }
    public void setPayloadFingerprint(String v) { this.payloadFingerprint = v; }
    public int getAttempts() { return attempts; }
    public void setAttempts(int v) { this.attempts = v; }
    public Instant getNextRetryAt() { return nextRetryAt; }
    public void setNextRetryAt(Instant v) { this.nextRetryAt = v; }
    public String getLastError() { return lastError; }
    public void setLastError(String v) { this.lastError = v; }
    public String getOwnerAccount() { return ownerAccount; }
    public void setOwnerAccount(String v) { this.ownerAccount = v; }
    public Instant getSentAt() { return sentAt; }
    public void setSentAt(Instant v) { this.sentAt = v; }
    public String getClaimedBy() { return claimedBy; }
    public void setClaimedBy(String v) { this.claimedBy = v; }
    public Instant getClaimedAt() { return claimedAt; }
    public void setClaimedAt(Instant v) { this.claimedAt = v; }
    public Instant getLeaseUntil() { return leaseUntil; }
    public void setLeaseUntil(Instant v) { this.leaseUntil = v; }
}
