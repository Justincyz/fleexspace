package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 接口异常队列（§2.7：对接层不产生无主异常）。每条异常绑连接、单据落点
 * （订单池条目/仓库）、责任人与出清路径，守「异常必有落点」。
 */
@Entity
@Table(name = "int_exception")
public class IntegrationExceptionRecord extends BaseEntity {

    public enum Type {
        VALIDATION_FAILED,
        SKU_PENDING_REVIEW,
        IDENTITY_CONFLICT,
        PAIRING_MISSING,
        RELEASE_BLOCKED,
        DEAD_LETTER,
        CALLBACK_FAILED,
        UNMAPPED_STATUS
    }

    public enum Status { OPEN, RESOLVED }

    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    @Column(name = "pool_entry_id")
    private Long poolEntryId;

    /** 预报池落点（盘点 A2；与订单池 pool_entry_id 分开，不混义）。 */
    @Column(name = "forecast_pool_entry_id")
    private Long forecastPoolEntryId;

    @Column(name = "warehouse_id")
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private Type type;

    @Column(nullable = false, length = 1024)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.OPEN;

    /** 责任人（运营对接岗账号；建单时取连接开通人或系统岗）。 */
    @Column(name = "owner_account", length = 64)
    private String ownerAccount;

    @Column(name = "resolved_by", length = 64)
    private String resolvedBy;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolution", length = 512)
    private String resolution;

    public Long getConnectionId() { return connectionId; }
    public void setConnectionId(Long v) { this.connectionId = v; }
    public Long getPoolEntryId() { return poolEntryId; }
    public void setPoolEntryId(Long v) { this.poolEntryId = v; }
    public Long getForecastPoolEntryId() { return forecastPoolEntryId; }
    public void setForecastPoolEntryId(Long v) { this.forecastPoolEntryId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Type getType() { return type; }
    public void setType(Type v) { this.type = v; }
    public String getReason() { return reason; }
    public void setReason(String v) { this.reason = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public String getOwnerAccount() { return ownerAccount; }
    public void setOwnerAccount(String v) { this.ownerAccount = v; }
    public String getResolvedBy() { return resolvedBy; }
    public void setResolvedBy(String v) { this.resolvedBy = v; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant v) { this.resolvedAt = v; }
    public String getResolution() { return resolution; }
    public void setResolution(String v) { this.resolution = v; }
}
