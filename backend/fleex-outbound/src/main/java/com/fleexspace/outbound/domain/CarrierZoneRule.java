package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 承运商 zone 规则（决策 D0018 / 规格 §5.9）：仓 × 承运商 × 收件邮编段 → zone。
 * zone 越小越近/越便宜，选仓比较依据。zone 表数据来源为 D0018 待定项——
 * 本表只提供维护/导入面，数据由运营按承运商官方表录入，系统不臆造。
 */
@Entity
@Table(name = "out_carrier_zone_rule",
        uniqueConstraints = @UniqueConstraint(columnNames = {
                "tenant_id", "warehouse_id", "carrier_code", "zip_from", "zip_to"}))
public class CarrierZoneRule extends BaseEntity {

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Column(name = "carrier_code", nullable = false, length = 32)
    private String carrierCode;

    /** 收件邮编段起（含），规范化大写去空格后比较。 */
    @Column(name = "zip_from", nullable = false, length = 32)
    private String zipFrom;

    /** 收件邮编段止（含）。 */
    @Column(name = "zip_to", nullable = false, length = 32)
    private String zipTo;

    @Column(nullable = false)
    private int zone;

    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getCarrierCode() { return carrierCode; }
    public void setCarrierCode(String v) { this.carrierCode = v; }
    public String getZipFrom() { return zipFrom; }
    public void setZipFrom(String v) { this.zipFrom = v; }
    public String getZipTo() { return zipTo; }
    public void setZipTo(String v) { this.zipTo = v; }
    public int getZone() { return zone; }
    public void setZone(int v) { this.zone = v; }
}
