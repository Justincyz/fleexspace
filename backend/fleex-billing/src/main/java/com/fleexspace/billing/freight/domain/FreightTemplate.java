package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 运费模板（规格 §7.4）：分区方案引用 + 重量段价格 + 计费规则（方式/单位制/除数/进位）。
 * 模板与物流费是**快照关系**：模板改动不传播到已建物流费（防价格事故），
 * 物流费侧提供差异提示与一键同步（TC-WP08-009）。
 */
@Entity
@Table(name = "bl_freight_template")
public class FreightTemplate extends BaseEntity {

    @Column(nullable = false, length = 128)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private FreightMethod method = FreightMethod.BAND_TOTAL;

    @Enumerated(EnumType.STRING)
    @Column(name = "unit_system", nullable = false, length = 8)
    private WeightUnit unitSystem = WeightUnit.KG;

    /** 体积重除数：KG → cm³/kg（公制 5000）；LB → in³/lb（英制 166，FedEx 类 250）。 */
    @Column(nullable = false)
    private int divisor = 5000;

    /** 重量进位开关（规格 §7.4 二值口径）：开 = 计费重向上取整到整数单位；关 = 真实重量落段。 */
    @Column(name = "weight_carry", nullable = false)
    private boolean weightCarry;

    // ---------- P0005 计费重管线参数（规格 §7.4）：与 Freight 同名同义，深拷贝快照时一并带过去 ----------

    /** 体积重触发模式（四选一）；ALWAYS = 现行无条件取大。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "volumetric_trigger_mode", nullable = false, length = 24)
    private VolumetricTriggerMode volumetricTriggerMode = VolumetricTriggerMode.ALWAYS;

    /** 体积阈值（触发模式 = VOLUME_THRESHOLD 时）：单位随模板体积单位（LB → in³，KG → cm³）。 */
    @Column(name = "volumetric_volume_threshold", precision = 19, scale = 3)
    private BigDecimal volumetricVolumeThreshold;

    /** 倍数阈值（触发模式 = MULTIPLE_THRESHOLD 时）：体积重 ≥ 实重 × 本倍数才按体积重计。 */
    @Column(name = "volumetric_multiple_threshold", precision = 19, scale = 6)
    private BigDecimal volumetricMultipleThreshold;

    /** 实重阈值（触发模式 = ACTUAL_WEIGHT_THRESHOLD 时）：单位随模板重量单位。 */
    @Column(name = "volumetric_actual_threshold", precision = 12, scale = 3)
    private BigDecimal volumetricActualThreshold;

    /** 进位步长（为空 = 沿用二值开关 weightCarry 口径；非空以步长为准）。 */
    @Column(name = "carry_step", precision = 12, scale = 3)
    private BigDecimal carryStep;

    /** 模板级最低计费重（可空 = 不设）。 */
    @Column(name = "min_billing_weight", precision = 12, scale = 3)
    private BigDecimal minBillingWeight;

    @Column(name = "zone_scheme_id")
    private Long zoneSchemeId;

    /** 段总价方式的超段续重单价（币种/单位重）：计费重超过最大段时，基础运费 = 最大段价 + (计费重 − 最大段结束重量) × 本单价。 */
    @Column(name = "overage_unit_price", precision = 19, scale = 6)
    private BigDecimal overageUnitPrice;

    /** 超段续重的计费重上限：超过即超段（校验落异常，规格 §7.4 / TC-WP07-010）。 */
    @Column(name = "overage_max_weight", precision = 12, scale = 3)
    private BigDecimal overageMaxWeight;

    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public FreightMethod getMethod() { return method; }
    public void setMethod(FreightMethod v) { this.method = v; }
    public WeightUnit getUnitSystem() { return unitSystem; }
    public void setUnitSystem(WeightUnit v) { this.unitSystem = v; }
    public int getDivisor() { return divisor; }
    public void setDivisor(int v) { this.divisor = v; }
    public boolean isWeightCarry() { return weightCarry; }
    public void setWeightCarry(boolean v) { this.weightCarry = v; }
    public VolumetricTriggerMode getVolumetricTriggerMode() { return volumetricTriggerMode; }
    public void setVolumetricTriggerMode(VolumetricTriggerMode v) { this.volumetricTriggerMode = v; }
    public BigDecimal getVolumetricVolumeThreshold() { return volumetricVolumeThreshold; }
    public void setVolumetricVolumeThreshold(BigDecimal v) { this.volumetricVolumeThreshold = v; }
    public BigDecimal getVolumetricMultipleThreshold() { return volumetricMultipleThreshold; }
    public void setVolumetricMultipleThreshold(BigDecimal v) { this.volumetricMultipleThreshold = v; }
    public BigDecimal getVolumetricActualThreshold() { return volumetricActualThreshold; }
    public void setVolumetricActualThreshold(BigDecimal v) { this.volumetricActualThreshold = v; }
    public BigDecimal getCarryStep() { return carryStep; }
    public void setCarryStep(BigDecimal v) { this.carryStep = v; }
    public BigDecimal getMinBillingWeight() { return minBillingWeight; }
    public void setMinBillingWeight(BigDecimal v) { this.minBillingWeight = v; }
    public Long getZoneSchemeId() { return zoneSchemeId; }
    public void setZoneSchemeId(Long v) { this.zoneSchemeId = v; }
    public BigDecimal getOverageUnitPrice() { return overageUnitPrice; }
    public void setOverageUnitPrice(BigDecimal v) { this.overageUnitPrice = v; }
    public BigDecimal getOverageMaxWeight() { return overageMaxWeight; }
    public void setOverageMaxWeight(BigDecimal v) { this.overageMaxWeight = v; }
}
