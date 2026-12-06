package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.WeightUnit;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 计费重换算（规格 §7.4）：实重与体积重取大，口径在物流费级（除数/进位/单位制），不上提为仓库级全局设置。
 * 体积重：KG 制 = 体积(cm³) / 除数；LB 制 = 体积(in³) / 除数（1 in³ = 16.387064 cm³）。
 * 重量进位只有二值开关（P0005 计费重管线未并入规格）：开 = 向上取整到整数单位；关 = 真实重量。
 * 本类同时预留管线接缝：{@link #applyCarry} 即管线「进位」一段，后续步长进位/最低计费重
 * 经补丁单并入规格后在此扩展（见 README §11 未做项）。
 */
public final class BillingWeights {

    public static final BigDecimal KG_PER_LB = new BigDecimal("0.45359237");
    public static final BigDecimal CM3_PER_IN3 = new BigDecimal("16.387064");

    private BillingWeights() {
    }

    public static BigDecimal kgToLb(BigDecimal kg) {
        return kg.divide(KG_PER_LB, 6, RoundingMode.HALF_UP);
    }

    public static BigDecimal lbToKg(BigDecimal lb) {
        return lb.multiply(KG_PER_LB);
    }

    /** 实重换算到物流费单位。 */
    public static BigDecimal actualInUnit(BigDecimal actualKg, WeightUnit unit) {
        return unit == WeightUnit.LB ? kgToLb(actualKg) : actualKg;
    }

    /** 体积重（物流费单位）：体积 cm³ 先按单位制换算体积单位，再除以除数。 */
    public static BigDecimal volumetricInUnit(BigDecimal volumeCm3, WeightUnit unit, int divisor) {
        if (volumeCm3 == null || divisor <= 0) {
            return BigDecimal.ZERO;
        }
        if (unit == WeightUnit.LB) {
            BigDecimal volumeIn3 = volumeCm3.divide(CM3_PER_IN3, 6, RoundingMode.HALF_UP);
            return volumeIn3.divide(BigDecimal.valueOf(divisor), 6, RoundingMode.HALF_UP);
        }
        return volumeCm3.divide(BigDecimal.valueOf(divisor), 6, RoundingMode.HALF_UP);
    }

    /** 单包裹计费重 = max(实重, 体积重)，随后按进位开关处理（均在物流费单位下）。 */
    public static BigDecimal billingWeight(BigDecimal actualKg, BigDecimal volumeCm3,
                                           WeightUnit unit, int divisor, boolean weightCarry) {
        BigDecimal actual = actualInUnit(actualKg, unit);
        BigDecimal volumetric = volumetricInUnit(volumeCm3, unit, divisor);
        return applyCarry(actual.max(volumetric), weightCarry);
    }

    /** 进位一段（管线接缝）：开 = 向上取整到整数单位；关 = 原值。 */
    public static BigDecimal applyCarry(BigDecimal weight, boolean weightCarry) {
        return weightCarry ? weight.setScale(0, RoundingMode.CEILING) : weight;
    }

    /**
     * 体积重除数的 kg 等效值（校验侧以 kg 计费重判定用）：
     * LB 制除数 D(in³/lb) → D_kg = D × 16.387064 / 0.45359237（166 → ≈5997，5000 制恒等）。
     */
    public static int divisorKgEquivalent(WeightUnit unit, int divisor) {
        if (unit == WeightUnit.KG) {
            return divisor;
        }
        return BigDecimal.valueOf(divisor).multiply(CM3_PER_IN3)
                .divide(KG_PER_LB, 0, RoundingMode.HALF_UP).intValue();
    }
}
