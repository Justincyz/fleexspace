package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 费用项规则行（规格 §7.2）：一行 = 条件集（FeeItemCondition，≤3 个、AND）+ 分档价格（FeeItemTier）。
 * 同一费用项的多行规则命中后叠加计费。
 */
@Entity
@Table(name = "bl_fee_item_rule")
public class FeeItemRule extends BaseEntity {

    @Column(name = "fee_item_id", nullable = false)
    private Long feeItemId;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    public Long getFeeItemId() { return feeItemId; }
    public void setFeeItemId(Long v) { this.feeItemId = v; }
    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int v) { this.sortOrder = v; }
}
