package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 物流费（规格 §7.4）：分区（快照行）+ 重量段价格（快照）+ 附加费，三部分组成，绑一个渠道。
 * 一条物流费可被多个方案共享（经 PlanFreight 挂载）；一个方案可挂多条物流费（按渠道）。
 * 由模板建置时深拷贝模板的段表/参数与分区方案的行（快照），此后与模板独立演进，
 * 仅经「一键同步」显式对齐（TC-WP08-009）。
 */
@Entity
@Table(name = "bl_freight")
public class Freight extends BaseEntity {

    @Column(nullable = false, length = 128)
    private String name;

    /** 绑定渠道编码（建置顺序：物流费新建须先选渠道，TC-WP08-019）。 */
    @Column(name = "channel_code", nullable = false, length = 64)
    private String channelCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private FreightMethod method = FreightMethod.BAND_TOTAL;

    @Enumerated(EnumType.STRING)
    @Column(name = "unit_system", nullable = false, length = 8)
    private WeightUnit unitSystem = WeightUnit.KG;

    @Column(nullable = false)
    private int divisor = 5000;

    @Column(name = "weight_carry", nullable = false)
    private boolean weightCarry;

    // ---------- P0005 计费重管线参数（规格 §7.4）：默认值 = 现行口径，既有物流费不迁移、不改义 ----------

    /** 体积重触发模式（四选一）；ALWAYS = 现行无条件取大。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "volumetric_trigger_mode", nullable = false, length = 24)
    private VolumetricTriggerMode volumetricTriggerMode = VolumetricTriggerMode.ALWAYS;

    /** 体积阈值（触发模式 = VOLUME_THRESHOLD 时）：单位随本物流费体积单位（LB → in³，KG → cm³），如 1728 in³。 */
    @Column(name = "volumetric_volume_threshold", precision = 19, scale = 3)
    private BigDecimal volumetricVolumeThreshold;

    /** 倍数阈值（触发模式 = MULTIPLE_THRESHOLD 时）：体积重 ≥ 实重 × 本倍数才按体积重计，如 2.0。 */
    @Column(name = "volumetric_multiple_threshold", precision = 19, scale = 6)
    private BigDecimal volumetricMultipleThreshold;

    /** 实重阈值（触发模式 = ACTUAL_WEIGHT_THRESHOLD 时）：单位随本物流费重量单位，实重 > 本值才取大。 */
    @Column(name = "volumetric_actual_threshold", precision = 12, scale = 3)
    private BigDecimal volumetricActualThreshold;

    /**
     * 进位步长（单位随本物流费重量单位，如 1 / 0.5 / 0.1 / 0.001 克级）：
     * 为空 = 沿用二值开关 weightCarry 的现行口径（开 → 步长 1、关 → 不进位）；非空以步长为准。
     */
    @Column(name = "carry_step", precision = 12, scale = 3)
    private BigDecimal carryStep;

    /** 物流费级最低计费重（可空 = 不设）；管线 ② 与命中附加费携带值一并取大。 */
    @Column(name = "min_billing_weight", precision = 12, scale = 3)
    private BigDecimal minBillingWeight;

    /** 来源模板（快照出处；手工建置为空）。 */
    @Column(name = "source_template_id")
    private Long sourceTemplateId;

    /** 来源分区方案（「引入分区规则」的出处；分区行本身是本物流费的快照）。 */
    @Column(name = "source_zone_scheme_id")
    private Long sourceZoneSchemeId;

    @Column(name = "overage_unit_price", precision = 19, scale = 6)
    private BigDecimal overageUnitPrice;

    @Column(name = "overage_max_weight", precision = 12, scale = 3)
    private BigDecimal overageMaxWeight;

    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getChannelCode() { return channelCode; }
    public void setChannelCode(String v) { this.channelCode = v; }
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
    public Long getSourceTemplateId() { return sourceTemplateId; }
    public void setSourceTemplateId(Long v) { this.sourceTemplateId = v; }
    public Long getSourceZoneSchemeId() { return sourceZoneSchemeId; }
    public void setSourceZoneSchemeId(Long v) { this.sourceZoneSchemeId = v; }
    public BigDecimal getOverageUnitPrice() { return overageUnitPrice; }
    public void setOverageUnitPrice(BigDecimal v) { this.overageUnitPrice = v; }
    public BigDecimal getOverageMaxWeight() { return overageMaxWeight; }
    public void setOverageMaxWeight(BigDecimal v) { this.overageMaxWeight = v; }
}
