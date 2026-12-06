package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 销毁审批留痕（批次 D 修正口径）：领星实测销毁一键无确认、无审批、无留痕——复刻强制
 * 二次确认 + 审批 + 全程留痕（落点/数量/操作人/审批人/申请与执行时间），审批通过后在同一事务内
 * 执行次品入账与销毁扣减（TC-WP04-011）。
 */
@Entity
@Table(name = "in_destruction_audit")
public class DestructionAudit extends BaseEntity {

    public enum Status { PENDING_APPROVAL, EXECUTED, REJECTED }

    @Column(nullable = false)
    private Long returnOrderId;

    @Column(nullable = false)
    private Long returnLineId;

    /** 销毁落点库位（异常/销毁区）。 */
    @Column(nullable = false)
    private Long locationId;

    @Column(nullable = false)
    private int qty;

    @Column(nullable = false, length = 64)
    private String operator;

    @Column(length = 64)
    private String approver;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.PENDING_APPROVAL;

    @Column(nullable = false)
    private Instant requestedAt;

    @Column
    private Instant executedAt;

    public Long getReturnOrderId() { return returnOrderId; }
    public void setReturnOrderId(Long v) { this.returnOrderId = v; }
    public Long getReturnLineId() { return returnLineId; }
    public void setReturnLineId(Long v) { this.returnLineId = v; }
    public Long getLocationId() { return locationId; }
    public void setLocationId(Long v) { this.locationId = v; }
    public int getQty() { return qty; }
    public void setQty(int v) { this.qty = v; }
    public String getOperator() { return operator; }
    public void setOperator(String v) { this.operator = v; }
    public String getApprover() { return approver; }
    public void setApprover(String v) { this.approver = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public Instant getRequestedAt() { return requestedAt; }
    public void setRequestedAt(Instant v) { this.requestedAt = v; }
    public Instant getExecutedAt() { return executedAt; }
    public void setExecutedAt(Instant v) { this.executedAt = v; }
}
