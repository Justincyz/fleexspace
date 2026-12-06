package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 外挂燃油费率表（规格 §7.5，补丁 P0002）：按周期维护的官方费率来源（如承运商官网燃油费率）。
 * 只追加新周期、不改历史行；计费时按计费日期命中当期行，实际费率 = 当期值 × 折扣系数，
 * 并把三者快照进费用单 calc_trace，历史账单不随费率表更新漂移（TC-WP08-039）。
 */
@Entity
@Table(name = "bl_fuel_rate_table")
public class FuelRateTable extends BaseEntity {

    @Column(nullable = false, length = 128)
    private String name;

    /** 费率来源标识（如 FEDEX_OFFICIAL）。 */
    @Column(name = "source_code", nullable = false, length = 64)
    private String sourceCode;

    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getSourceCode() { return sourceCode; }
    public void setSourceCode(String v) { this.sourceCode = v; }
}
