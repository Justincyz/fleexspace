package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 退件单（规格 §5.4）。类型：买家退件 / 平台退件（移除单号非必填）/ 服务商退件（无人工建单入口，
 * 只能系统自动归类产生，批次 L3）。arrivalStatus 为 F3 口径：到仓状态由收货登记事件驱动，
 * 登记即 ARRIVED，后续清点/处理不再回退（领星「已处理仍显示未到仓」为缺陷，不复刻）。
 */
@Entity
@Table(name = "in_return_order")
public class ReturnOrder extends BaseEntity {

    public enum Type { BUYER, PLATFORM, PROVIDER }

    public enum Status { FORECAST, RECEIVED, COUNTING, COUNTED, PROCESSED }

    public enum ArrivalStatus { NOT_ARRIVED, ARRIVED }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Type type;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    @Column(length = 64)
    private String trackingNo;

    /** 平台退件移除单号（非必填）。 */
    @Column(length = 64)
    private String removalOrderNo;

    @Column(nullable = false)
    private boolean fba;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.FORECAST;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ArrivalStatus arrivalStatus = ArrivalStatus.NOT_ARRIVED;

    /** 退货出库申请标记（仅 FBA 退件适用）。 */
    @Column(nullable = false)
    private boolean returnOutboundRequested;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Type getType() { return type; }
    public void setType(Type v) { this.type = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getTrackingNo() { return trackingNo; }
    public void setTrackingNo(String v) { this.trackingNo = v; }
    public String getRemovalOrderNo() { return removalOrderNo; }
    public void setRemovalOrderNo(String v) { this.removalOrderNo = v; }
    public boolean isFba() { return fba; }
    public void setFba(boolean v) { this.fba = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public ArrivalStatus getArrivalStatus() { return arrivalStatus; }
    public void setArrivalStatus(ArrivalStatus v) { this.arrivalStatus = v; }
    public boolean isReturnOutboundRequested() { return returnOutboundRequested; }
    public void setReturnOutboundRequested(boolean v) { this.returnOutboundRequested = v; }
}
