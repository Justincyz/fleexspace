package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 方案仓租表（规格 §7.3）：按库存类型分别定价，费率 = 库龄分档 × 12 个日历月矩阵（PlanRentTier / PlanRentTierRate）。
 * 免费期用「低库龄档费率 = 0」表达；缺月（无费率）在保存时报警、出单时标注 0 元原因，禁止静默 0（复刻修正，TC-WP07-018）。
 */
@Entity
@Table(name = "bl_plan_rent_table")
public class PlanRentTable extends BaseEntity {

    public enum InventoryType {
        /** 产品库存（一件代发） */
        PRODUCT,
        /** 箱库存（转运） */
        BOX,
        /** 退货库存（退件） */
        RETURN
    }

    @Column(name = "plan_id", nullable = false)
    private Long planId;

    @Enumerated(EnumType.STRING)
    @Column(name = "inventory_type", nullable = false, length = 16)
    private InventoryType inventoryType;

    /** 最小计费体积（CBM）：当日计费体积低于此值时按此值计（可空 = 不设）。 */
    @Column(name = "min_billable_volume_cbm", precision = 19, scale = 6)
    private java.math.BigDecimal minBillableVolumeCbm;

    public Long getPlanId() { return planId; }
    public void setPlanId(Long v) { this.planId = v; }
    public InventoryType getInventoryType() { return inventoryType; }
    public void setInventoryType(InventoryType v) { this.inventoryType = v; }
    public java.math.BigDecimal getMinBillableVolumeCbm() { return minBillableVolumeCbm; }
    public void setMinBillableVolumeCbm(java.math.BigDecimal v) { this.minBillableVolumeCbm = v; }
}
