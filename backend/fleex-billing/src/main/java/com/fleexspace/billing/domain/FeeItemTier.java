package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 费用项分档价格行：计费量落入 (rangeFrom, rangeTo] 时取 unitPrice。
 * rangeFrom 为空 = 无下限（不含端点语义由开区间统一处理），rangeTo 为空 = 无上限。
 */
@Entity
@Table(name = "bl_fee_item_tier")
public class FeeItemTier extends BaseEntity {

    @Column(name = "rule_id", nullable = false)
    private Long ruleId;

    @Column(name = "range_from", precision = 19, scale = 4)
    private BigDecimal rangeFrom;

    @Column(name = "range_to", precision = 19, scale = 4)
    private BigDecimal rangeTo;

    @Column(name = "unit_price", nullable = false, precision = 19, scale = 4)
    private BigDecimal unitPrice;

    public Long getRuleId() { return ruleId; }
    public void setRuleId(Long v) { this.ruleId = v; }
    public BigDecimal getRangeFrom() { return rangeFrom; }
    public void setRangeFrom(BigDecimal v) { this.rangeFrom = v; }
    public BigDecimal getRangeTo() { return rangeTo; }
    public void setRangeTo(BigDecimal v) { this.rangeTo = v; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal v) { this.unitPrice = v; }

    /** 落档判定：(from, to]。 */
    public boolean contains(BigDecimal measure) {
        if (rangeFrom != null && measure.compareTo(rangeFrom) <= 0) {
            return false;
        }
        return rangeTo == null || measure.compareTo(rangeTo) <= 0;
    }
}
