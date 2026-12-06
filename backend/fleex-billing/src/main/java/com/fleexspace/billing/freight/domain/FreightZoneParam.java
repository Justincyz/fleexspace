package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 分区行参数（公式型 / 首续重方式，规格 §7.4 P0001）：参数按分区行配置——
 * 公式型：baseFee（基础费/票）、unitPrice（计费重单价/单位重）、minCharge（最低收费/票，可空 = 不设下限）；
 * 首续重：firstWeight（首重重量）、firstPrice（首重价）、continuedUnitPrice（续重单价/单位重）。
 * 归属与 FreightBand 相同（TEMPLATE / FREIGHT 快照）。
 */
@Entity
@Table(name = "bl_freight_zone_param")
public class FreightZoneParam extends BaseEntity {

    @Enumerated(EnumType.STRING)
    @Column(name = "owner_type", nullable = false, length = 16)
    private FreightBand.OwnerType ownerType;

    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Column(name = "zone_code", nullable = false, length = 32)
    private String zoneCode;

    @Column(name = "base_fee", precision = 19, scale = 4)
    private BigDecimal baseFee;

    @Column(name = "unit_price", precision = 19, scale = 6)
    private BigDecimal unitPrice;

    @Column(name = "min_charge", precision = 19, scale = 4)
    private BigDecimal minCharge;

    @Column(name = "first_weight", precision = 12, scale = 3)
    private BigDecimal firstWeight;

    @Column(name = "first_price", precision = 19, scale = 4)
    private BigDecimal firstPrice;

    @Column(name = "continued_unit_price", precision = 19, scale = 6)
    private BigDecimal continuedUnitPrice;

    public FreightBand.OwnerType getOwnerType() { return ownerType; }
    public void setOwnerType(FreightBand.OwnerType v) { this.ownerType = v; }
    public Long getOwnerId() { return ownerId; }
    public void setOwnerId(Long v) { this.ownerId = v; }
    public String getZoneCode() { return zoneCode; }
    public void setZoneCode(String v) { this.zoneCode = v; }
    public BigDecimal getBaseFee() { return baseFee; }
    public void setBaseFee(BigDecimal v) { this.baseFee = v; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal v) { this.unitPrice = v; }
    public BigDecimal getMinCharge() { return minCharge; }
    public void setMinCharge(BigDecimal v) { this.minCharge = v; }
    public BigDecimal getFirstWeight() { return firstWeight; }
    public void setFirstWeight(BigDecimal v) { this.firstWeight = v; }
    public BigDecimal getFirstPrice() { return firstPrice; }
    public void setFirstPrice(BigDecimal v) { this.firstPrice = v; }
    public BigDecimal getContinuedUnitPrice() { return continuedUnitPrice; }
    public void setContinuedUnitPrice(BigDecimal v) { this.continuedUnitPrice = v; }
}
