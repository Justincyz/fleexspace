package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 收货差异记录（批次 A 修正口径）：领星实测少收无差异记录、无补收队列、无提醒，按预报对账必丢货——
 * 复刻强制：收货完成时凡实收 ≠ 预报即落差异记录；少收进补收队列（客户可见、待确认），按实收计费。
 * 补收上架完成后差异转 TOPUP_RECEIVED 闭环。
 */
@Entity
@Table(name = "in_inbound_discrepancy")
public class InboundDiscrepancy extends BaseEntity {

    public enum Type { SHORTAGE, OVERAGE }

    public enum Status { PENDING_CONFIRM, CONFIRMED, TOPUP_RECEIVED }

    @Column(nullable = false)
    private Long inboundOrderId;

    @Column(nullable = false)
    private Long inboundLineId;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Type type;

    @Column(nullable = false)
    private int forecastQty;

    @Column(nullable = false)
    private int receivedQty;

    /** 差异件数（少收/超收均为正数）。 */
    @Column(nullable = false)
    private int diffQty;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.PENDING_CONFIRM;

    public Long getInboundOrderId() { return inboundOrderId; }
    public void setInboundOrderId(Long v) { this.inboundOrderId = v; }
    public Long getInboundLineId() { return inboundLineId; }
    public void setInboundLineId(Long v) { this.inboundLineId = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Type getType() { return type; }
    public void setType(Type v) { this.type = v; }
    public int getForecastQty() { return forecastQty; }
    public void setForecastQty(int v) { this.forecastQty = v; }
    public int getReceivedQty() { return receivedQty; }
    public void setReceivedQty(int v) { this.receivedQty = v; }
    public int getDiffQty() { return diffQty; }
    public void setDiffQty(int v) { this.diffQty = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
