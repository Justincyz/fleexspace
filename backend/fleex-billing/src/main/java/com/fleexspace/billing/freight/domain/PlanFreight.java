package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 方案 × 物流费挂载行（规格 §7.1/§7.4）：方案 = 费用项集合 + 物流费集合 + 仓租表。
 * 一条物流费可被多个方案共享（TC-WP08-018 关联数 1→2），一个方案可挂多条物流费（按渠道）。
 */
@Entity
@Table(name = "bl_plan_freight",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "plan_id", "freight_id"}))
public class PlanFreight extends BaseEntity {

    @Column(name = "plan_id", nullable = false)
    private Long planId;

    @Column(name = "freight_id", nullable = false)
    private Long freightId;

    public Long getPlanId() { return planId; }
    public void setPlanId(Long v) { this.planId = v; }
    public Long getFreightId() { return freightId; }
    public void setFreightId(Long v) { this.freightId = v; }
}
