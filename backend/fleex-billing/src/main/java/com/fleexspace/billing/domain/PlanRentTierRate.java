package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;

/**
 * 仓租费率矩阵单元格（规格 §7.3）：库龄档 × 日历月 → 费率（币种/CBM/天）。
 * 某月无行（或费率为空）= 缺月：保存时报警、出单时该月仓租为 0 且单据标注「无费率」（TC-WP07-018）。
 */
@Entity
@Table(name = "bl_plan_rent_tier_rate",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "tier_id", "month"}))
public class PlanRentTierRate extends BaseEntity {

    @Column(name = "tier_id", nullable = false)
    private Long tierId;

    /** 日历月 1–12。 */
    @Column(nullable = false)
    private int month;

    @Column(precision = 19, scale = 6)
    private BigDecimal rate;

    public Long getTierId() { return tierId; }
    public void setTierId(Long v) { this.tierId = v; }
    public int getMonth() { return month; }
    public void setMonth(int v) { this.month = v; }
    public BigDecimal getRate() { return rate; }
    public void setRate(BigDecimal v) { this.rate = v; }
}
