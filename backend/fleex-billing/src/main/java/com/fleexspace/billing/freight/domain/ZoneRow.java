package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 分区行（规格 §7.4）：zone + 邮编段 [zipFrom, zipTo]。
 * zipFrom/zipTo 为空 = 无邮编范围行——领星原行为是全国通配并按行序首命中（批次 O 缺陷），
 * 复刻修正：无范围行禁止通配（不参与匹配）、保存时报警；匹配按最具体优先（见 ZoneMatcher）。
 * 哨兵段 00000-00000 是合法的普通行（只命中字面邮编 00000），不再承担通配语义（TC-WP08-008）。
 */
@Entity
@Table(name = "bl_zone_row")
public class ZoneRow extends BaseEntity {

    @Column(name = "scheme_id", nullable = false)
    private Long schemeId;

    @Column(name = "zone_code", nullable = false, length = 32)
    private String zoneCode;

    @Column(name = "zip_from", length = 32)
    private String zipFrom;

    @Column(name = "zip_to", length = 32)
    private String zipTo;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    public Long getSchemeId() { return schemeId; }
    public void setSchemeId(Long v) { this.schemeId = v; }
    public String getZoneCode() { return zoneCode; }
    public void setZoneCode(String v) { this.zoneCode = v; }
    public String getZipFrom() { return zipFrom; }
    public void setZipFrom(String v) { this.zipFrom = v; }
    public String getZipTo() { return zipTo; }
    public void setZipTo(String v) { this.zipTo = v; }
    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int v) { this.sortOrder = v; }

    /** 是否有邮编范围（无范围行不参与匹配，见类注释）。 */
    public boolean hasRange() {
        return zipFrom != null && zipTo != null;
    }
}
