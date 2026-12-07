package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.VolumetricTriggerMode;
import com.fleexspace.billing.freight.domain.WeightUnit;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 计费重换算与管线（规格 §7.4）：口径在物流费级（除数/触发模式/进位步长/最低计费重/单位制），
 * 不上提为仓库级全局设置。体积重：KG 制 = 体积(cm³) / 除数；LB 制 = 体积(in³) / 除数（1 in³ = 16.387064 cm³）。
 *
 * <p>**计费重管线（补丁 P0005，顺序固定）**：① 计算体积重并按触发模式判定取大 → ② 适用最低计费重取大
 * → ③ 按进位步长进位 → ④ 落重量段或代入公式（落段/代入在 FreightCalculationService）。
 * 触发模式四选一（见 {@link VolumetricTriggerMode}）；进位由二值开关扩展为步长参数——
 * {@code carryStep} 为空时沿用二值开关口径（开 = 步长 1、关 = 不进位），既有物流费不迁移、不改义。
 * {@link #pipeline} 逐步产出各级输入/参数/结果，供费用单与试算的 calc_trace 逐票重演（规格 §7.6）。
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

    /** 体积换算到物流费体积单位（KG 制 = cm³；LB 制 = in³）。触发模式的体积阈值按本单位比较。 */
    public static BigDecimal volumeInUnit(BigDecimal volumeCm3, WeightUnit unit) {
        if (volumeCm3 == null) {
            return BigDecimal.ZERO;
        }
        return unit == WeightUnit.LB
                ? volumeCm3.divide(CM3_PER_IN3, 6, RoundingMode.HALF_UP)
                : volumeCm3;
    }

    /** 体积重（物流费单位）：体积 cm³ 先按单位制换算体积单位，再除以除数。 */
    public static BigDecimal volumetricInUnit(BigDecimal volumeCm3, WeightUnit unit, int divisor) {
        if (volumeCm3 == null || divisor <= 0) {
            return BigDecimal.ZERO;
        }
        return volumeInUnit(volumeCm3, unit).divide(BigDecimal.valueOf(divisor), 6, RoundingMode.HALF_UP);
    }

    /**
     * 单包裹计费重（现行口径便捷入口）：max(实重, 体积重) 后按二值进位开关处理。
     * 等价于管线在「触发模式 = 总是、无最低计费重、步长沿用二值开关」下的结果。
     */
    public static BigDecimal billingWeight(BigDecimal actualKg, BigDecimal volumeCm3,
                                           WeightUnit unit, int divisor, boolean weightCarry) {
        return pipeline(actualKg, volumeCm3, unit, divisor, VolumetricTriggerMode.ALWAYS,
                null, null, null, null, weightCarry, null).billingWeight();
    }

    /** 进位一段（二值开关口径）：开 = 向上取整到整数单位；关 = 原值。步长 = 1 的特例。 */
    public static BigDecimal applyCarry(BigDecimal weight, boolean weightCarry) {
        return applyCarryStep(weight, weightCarry ? BigDecimal.ONE : null);
    }

    /**
     * 生效进位步长：{@code carryStep} 非空以步长为准；为空沿用二值开关（开 → 1、关 → null 不进位）。
     * 返回 null = 不进位。
     */
    public static BigDecimal effectiveCarryStep(boolean weightCarry, BigDecimal carryStep) {
        if (carryStep != null) {
            return carryStep.signum() > 0 ? carryStep : null;
        }
        return weightCarry ? BigDecimal.ONE : null;
    }

    /** 按步长向上进位：结果为不小于原值的最小步长整数倍；步长为空/非正 = 不进位（原值）。 */
    public static BigDecimal applyCarryStep(BigDecimal weight, BigDecimal step) {
        if (step == null || step.signum() <= 0) {
            return weight;
        }
        return weight.divide(step, 0, RoundingMode.CEILING).multiply(step);
    }

    /**
     * 管线逐步结果（规格 §7.4/§7.6）：各级输入、参数与结果齐全，calc_trace 据此逐票重演。
     *
     * @param actual           实重（物流费单位）
     * @param volumetric       体积重（物流费单位）
     * @param volume           包裹体积（物流费体积单位，体积阈值判定用）
     * @param triggerMode      触发模式
     * @param triggerApplied   本票体积重是否参与取大（触发判定结果）
     * @param afterTrigger     管线 ① 结果：触发取大后（未达触发 = 实重）
     * @param afterMin         管线 ② 结果：适用最低计费重取大后
     * @param billingWeight    管线 ③ 结果：进位后计费重（管线 ④ 落段/代入由调用方完成）
     * @param triggerDesc      触发判定说明（模式、参数、判定值，进 calc_trace）
     * @param carryStepApplied 生效进位步长（null = 不进位）
     */
    public record PipelineResult(BigDecimal actual, BigDecimal volumetric, BigDecimal volume,
                                 VolumetricTriggerMode triggerMode, boolean triggerApplied,
                                 BigDecimal afterTrigger, BigDecimal afterMin, BigDecimal billingWeight,
                                 String triggerDesc, BigDecimal carryStepApplied) {
    }

    /**
     * 计费重管线 ①②③（物流费级）：触发判定 → 最低计费重 → 步长进位。
     *
     * @param minBillingWeight 管线 ② 的最低计费重（调用方已取 max(物流费级, 命中附加费携带)，可空 = 不设）
     * @param weightCarry      二值进位开关（carryStep 为空时的现行口径来源）
     * @param carryStep        进位步长（非空以步长为准，覆盖二值开关）
     */
    public static PipelineResult pipeline(BigDecimal actualKg, BigDecimal volumeCm3, WeightUnit unit, int divisor,
                                          VolumetricTriggerMode mode,
                                          BigDecimal volumeThreshold, BigDecimal multipleThreshold,
                                          BigDecimal actualThreshold,
                                          BigDecimal minBillingWeight,
                                          boolean weightCarry, BigDecimal carryStep) {
        BigDecimal actual = actualInUnit(actualKg, unit);
        BigDecimal volume = volumeInUnit(volumeCm3, unit);
        BigDecimal volumetric = volumetricInUnit(volumeCm3, unit, divisor);
        VolumetricTriggerMode m = mode == null ? VolumetricTriggerMode.ALWAYS : mode;

        boolean applied;
        String desc;
        switch (m) {
            case VOLUME_THRESHOLD -> {
                if (volumeThreshold == null) {
                    applied = true;
                    desc = "触发模式=体积阈值（阈值未配置，按总是取大）";
                } else {
                    applied = volume.compareTo(volumeThreshold) > 0;
                    desc = "触发模式=体积阈值，体积 " + volume.toPlainString() + (applied ? " > " : " ≤ ")
                            + "阈值 " + volumeThreshold.toPlainString() + (applied ? "，体积重取大" : "，按实重");
                }
            }
            case MULTIPLE_THRESHOLD -> {
                if (multipleThreshold == null) {
                    applied = true;
                    desc = "触发模式=倍数阈值（倍数未配置，按总是取大）";
                } else {
                    BigDecimal line = actual.multiply(multipleThreshold);
                    applied = volumetric.compareTo(line) >= 0;
                    desc = "触发模式=倍数阈值，体积重 " + volumetric.toPlainString()
                            + (applied ? " ≥ " : " < ") + "实重×" + multipleThreshold.toPlainString()
                            + "=" + line.toPlainString() + (applied ? "，按体积重" : "，按实重");
                }
            }
            case ACTUAL_WEIGHT_THRESHOLD -> {
                if (actualThreshold == null) {
                    applied = true;
                    desc = "触发模式=实重阈值（阈值未配置，按总是取大）";
                } else {
                    applied = actual.compareTo(actualThreshold) > 0;
                    desc = "触发模式=实重阈值，实重 " + actual.toPlainString() + (applied ? " > " : " ≤ ")
                            + "阈值 " + actualThreshold.toPlainString() + (applied ? "，体积重取大" : "，按实重");
                }
            }
            default -> {
                applied = true;
                desc = "触发模式=总是，体积重与实重取大";
            }
        }
        BigDecimal afterTrigger = applied ? actual.max(volumetric) : actual;
        BigDecimal afterMin = minBillingWeight != null && afterTrigger.compareTo(minBillingWeight) < 0
                ? minBillingWeight : afterTrigger;
        BigDecimal step = effectiveCarryStep(weightCarry, carryStep);
        BigDecimal billing = applyCarryStep(afterMin, step);
        return new PipelineResult(actual, volumetric, volume, m, applied,
                afterTrigger, afterMin, billing, desc, step);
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
