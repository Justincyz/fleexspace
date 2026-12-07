package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.util.List;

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

    /** 匹配方式（规格 §7.4，补丁 P0005）：RANGE = 现行区间段；PREFIX 时前缀存 zipFrom；LIST 时值集存 matchValues。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "match_type", nullable = false, length = 8)
    private ZoneMatchType matchType = ZoneMatchType.RANGE;

    /** 清单值集（匹配方式 = LIST 时）：换行分隔的邮编枚举，须承载千行级清单（如偏远/岛屿邮编表）。 */
    @Column(name = "match_values", columnDefinition = "TEXT")
    private String matchValues;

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
    public ZoneMatchType getMatchType() { return matchType; }
    public void setMatchType(ZoneMatchType v) { this.matchType = v; }
    public String getMatchValues() { return matchValues; }
    public void setMatchValues(String v) { this.matchValues = v; }

    /** 是否有邮编范围（无范围行不参与匹配，见类注释）。 */
    public boolean hasRange() {
        return zipFrom != null && zipTo != null;
    }

    /** 清单值集解析（匹配方式 = LIST 时）：按换行/逗号拆分、去空白与空值。 */
    public List<String> listValues() {
        return parseListValues(matchValues);
    }

    public void setListValues(List<String> values) {
        this.matchValues = values == null ? null
                : String.join("\n", values.stream().map(String::trim).filter(v -> !v.isEmpty()).toList());
    }

    public static List<String> parseListValues(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return List.of(raw.split("[\\n,;]+")).stream()
                .map(String::trim).filter(v -> !v.isEmpty()).toList();
    }
}
