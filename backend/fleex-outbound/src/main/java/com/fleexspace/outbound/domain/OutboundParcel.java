package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 出库包裹（拆包/装箱产物，TC-WP05-010）：无子单号，包裹序号 1..n 记于同一出库单；
 * OMS 侧按包裹维度可见、可单独管理（出库前可移除单个包裹）。每箱必填重量与长宽高。
 * 计费含义：基础运费按包裹逐个计（规格 §5.2）——包裹清单整体经费用接缝传给 WP-07/WP-08。
 */
@Entity
@Table(name = "out_outbound_parcel")
public class OutboundParcel extends BaseEntity {

    public enum Status { PACKED, SHIPPED, REMOVED }

    @Column(nullable = false)
    private Long outboundOrderId;

    @Column(nullable = false)
    private int parcelNo;

    @Column(nullable = false, precision = 12, scale = 3)
    private BigDecimal weightKg;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal lengthCm;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal widthCm;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal heightCm;

    @Column(length = 64)
    private String trackingNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PACKED;

    public Long getOutboundOrderId() { return outboundOrderId; }
    public void setOutboundOrderId(Long v) { this.outboundOrderId = v; }
    public int getParcelNo() { return parcelNo; }
    public void setParcelNo(int v) { this.parcelNo = v; }
    public BigDecimal getWeightKg() { return weightKg; }
    public void setWeightKg(BigDecimal v) { this.weightKg = v; }
    public BigDecimal getLengthCm() { return lengthCm; }
    public void setLengthCm(BigDecimal v) { this.lengthCm = v; }
    public BigDecimal getWidthCm() { return widthCm; }
    public void setWidthCm(BigDecimal v) { this.widthCm = v; }
    public BigDecimal getHeightCm() { return heightCm; }
    public void setHeightCm(BigDecimal v) { this.heightCm = v; }
    public String getTrackingNo() { return trackingNo; }
    public void setTrackingNo(String v) { this.trackingNo = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
