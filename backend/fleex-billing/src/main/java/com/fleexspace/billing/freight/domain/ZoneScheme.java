package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 分区方案（规格 §7.4 / §4 ZoneScheme）：国家 + 分区行集合，独立主数据，
 * 被运费模板引用、被物流费以快照方式「引入分区规则」。行匹配口径见 ZoneRow 与 ZoneMatcher。
 */
@Entity
@Table(name = "bl_zone_scheme")
public class ZoneScheme extends BaseEntity {

    @Column(nullable = false, length = 128)
    private String name;

    @Column(nullable = false, length = 64)
    private String country;

    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getCountry() { return country; }
    public void setCountry(String v) { this.country = v; }
}
