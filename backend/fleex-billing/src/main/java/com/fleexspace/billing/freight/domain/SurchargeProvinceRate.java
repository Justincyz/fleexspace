package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 税费「百分比+省州」形态的省州比例行（规格 §7.5）：按目的地省/州取对应比例；
 * 目的地不在表内时回退税费项的默认比例（FreightSurcharge.ratePct）并在 calc_trace 留痕（TC-WP08-041），
 * 不静默按 0、也不按最高档。
 */
@Entity
@Table(name = "bl_surcharge_province_rate")
public class SurchargeProvinceRate extends BaseEntity {

    @Column(name = "surcharge_id", nullable = false)
    private Long surchargeId;

    @Column(nullable = false, length = 64)
    private String province;

    @Column(name = "rate_pct", nullable = false, precision = 19, scale = 6)
    private BigDecimal ratePct;

    public Long getSurchargeId() { return surchargeId; }
    public void setSurchargeId(Long v) { this.surchargeId = v; }
    public String getProvince() { return province; }
    public void setProvince(String v) { this.province = v; }
    public BigDecimal getRatePct() { return ratePct; }
    public void setRatePct(BigDecimal v) { this.ratePct = v; }
}
