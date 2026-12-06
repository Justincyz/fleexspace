package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;

/**
 * 方案 × 费用项挂载行（规格 §7.1）：含方案级「调整」——仅加 / 减 / 乘三型（TC-WP07-003），
 * 调整按方案存储（同费用项在不同方案可不同），按件逐件字面执行（批次 M §M2 实测）：
 * 加 0.5 → 单价 +0.5/件；减 0.2 → 单价 −0.2/件；乘按有效倍率执行。
 * 「乘」的百分比输入陷阱（TC-WP07-005 ★）：输入「乘 1.20 %」时有效倍率 = 1.20/100 = 0.012，
 * 系统按字面百分比执行（领星实扣 $10 → $0.12）；复刻必须在配置期明示换算结果并二次确认
 * （adjustmentConfirmed=false 时保存被拦截，见 PricingPlanService.previewAdjustment）。
 */
@Entity
@Table(name = "bl_plan_fee_item",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "plan_id", "fee_item_id"}))
public class PlanFeeItem extends BaseEntity {

    public enum AdjustmentType { NONE, ADD, SUBTRACT, MULTIPLY }

    /** 调整值输入形态：LITERAL = 直接数值（加/减的金额、乘的倍率）；PERCENT = 百分比数（仅乘，如 1.20 表示 1.20%）。 */
    public enum AdjustmentInput { LITERAL, PERCENT }

    @Column(name = "plan_id", nullable = false)
    private Long planId;

    @Column(name = "fee_item_id", nullable = false)
    private Long feeItemId;

    @Enumerated(EnumType.STRING)
    @Column(name = "adjustment_type", nullable = false, length = 16)
    private AdjustmentType adjustmentType = AdjustmentType.NONE;

    /** 调整原始输入值（加/减 = 金额；乘 LITERAL = 倍率、PERCENT = 百分比数）。 */
    @Column(name = "adjustment_value", precision = 19, scale = 6)
    private BigDecimal adjustmentValue;

    @Enumerated(EnumType.STRING)
    @Column(name = "adjustment_input", length = 16)
    private AdjustmentInput adjustmentInput = AdjustmentInput.LITERAL;

    /** 配置期二次确认标记（乘百分比、以及任何调整的明示确认；未确认不得保存生效，TC-WP07-005）。 */
    @Column(name = "adjustment_confirmed", nullable = false)
    private boolean adjustmentConfirmed = false;

    public Long getPlanId() { return planId; }
    public void setPlanId(Long v) { this.planId = v; }
    public Long getFeeItemId() { return feeItemId; }
    public void setFeeItemId(Long v) { this.feeItemId = v; }
    public AdjustmentType getAdjustmentType() { return adjustmentType; }
    public void setAdjustmentType(AdjustmentType v) { this.adjustmentType = v; }
    public BigDecimal getAdjustmentValue() { return adjustmentValue; }
    public void setAdjustmentValue(BigDecimal v) { this.adjustmentValue = v; }
    public AdjustmentInput getAdjustmentInput() { return adjustmentInput; }
    public void setAdjustmentInput(AdjustmentInput v) { this.adjustmentInput = v; }
    public boolean isAdjustmentConfirmed() { return adjustmentConfirmed; }
    public void setAdjustmentConfirmed(boolean v) { this.adjustmentConfirmed = v; }

    /** 乘的有效倍率：PERCENT 输入按字面百分比换算（1.20 → 0.012），LITERAL 即原值。 */
    public BigDecimal effectiveMultiplier() {
        if (adjustmentType != AdjustmentType.MULTIPLY || adjustmentValue == null) {
            return null;
        }
        if (adjustmentInput == AdjustmentInput.PERCENT) {
            return adjustmentValue.movePointLeft(2);
        }
        return adjustmentValue;
    }

    /** 调整后单价（字面执行）：NONE 原价；加/减 ± 值（不低于 0）；乘 × 有效倍率。 */
    public BigDecimal adjustedUnitPrice(BigDecimal unitPrice) {
        if (adjustmentType == null || adjustmentType == AdjustmentType.NONE || adjustmentValue == null) {
            return unitPrice;
        }
        return switch (adjustmentType) {
            case ADD -> unitPrice.add(adjustmentValue);
            case SUBTRACT -> unitPrice.subtract(adjustmentValue).max(BigDecimal.ZERO);
            case MULTIPLY -> unitPrice.multiply(effectiveMultiplier());
            case NONE -> unitPrice;
        };
    }
}
