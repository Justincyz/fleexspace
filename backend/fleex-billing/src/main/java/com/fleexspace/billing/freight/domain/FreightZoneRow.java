package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 物流费的分区行快照（规格 §7.4）：由「引入分区规则」从分区方案深拷贝，此后独立于方案演进。
 * 匹配口径与 ZoneRow 相同：无范围行不通配、最具体优先（ZoneMatcher 共用）。
 */
@Entity
@Table(name = "bl_freight_zone_row")
public class FreightZoneRow extends BaseEntity {

    @Column(name = "freight_id", nullable = false)
    private Long freightId;

    @Column(name = "zone_code", nullable = false, length = 32)
    private String zoneCode;

    @Column(name = "zip_from", length = 32)
    private String zipFrom;

    @Column(name = "zip_to", length = 32)
    private String zipTo;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    public Long getFreightId() { return freightId; }
    public void setFreightId(Long v) { this.freightId = v; }
    public String getZoneCode() { return zoneCode; }
    public void setZoneCode(String v) { this.zoneCode = v; }
    public String getZipFrom() { return zipFrom; }
    public void setZipFrom(String v) { this.zipFrom = v; }
    public String getZipTo() { return zipTo; }
    public void setZipTo(String v) { this.zipTo = v; }
    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int v) { this.sortOrder = v; }

    public boolean hasRange() {
        return zipFrom != null && zipTo != null;
    }
}
