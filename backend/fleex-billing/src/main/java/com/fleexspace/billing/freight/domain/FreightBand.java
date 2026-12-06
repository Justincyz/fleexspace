package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 重量段（段总价方式）：以「结束重量（≤）」为键（与供应商导入文件 End Weight 列同构）——
 * 段 = (上一段结束重量, 本段结束重量]，价格为该分区该段的每票总价。
 * 归属二选一：运费模板（TEMPLATE）或物流费快照（FREIGHT），结构相同、独立演进。
 * 段界表示敏感性（TC-WP08-015）：落段按段表结束重量的小数位数对计费重定标后再命中（见 BandMatcher）。
 */
@Entity
@Table(name = "bl_freight_band")
public class FreightBand extends BaseEntity {

    public enum OwnerType { TEMPLATE, FREIGHT }

    @Enumerated(EnumType.STRING)
    @Column(name = "owner_type", nullable = false, length = 16)
    private OwnerType ownerType;

    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Column(name = "zone_code", nullable = false, length = 32)
    private String zoneCode;

    /** 结束重量（本物流费/模板重量单位，≤3 位小数，导入校验见 BandImportService）。 */
    @Column(name = "end_weight", nullable = false, precision = 12, scale = 3)
    private BigDecimal endWeight;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal price;

    public OwnerType getOwnerType() { return ownerType; }
    public void setOwnerType(OwnerType v) { this.ownerType = v; }
    public Long getOwnerId() { return ownerId; }
    public void setOwnerId(Long v) { this.ownerId = v; }
    public String getZoneCode() { return zoneCode; }
    public void setZoneCode(String v) { this.zoneCode = v; }
    public BigDecimal getEndWeight() { return endWeight; }
    public void setEndWeight(BigDecimal v) { this.endWeight = v; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal v) { this.price = v; }
}
