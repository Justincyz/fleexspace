package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 物流费附加费（规格 §7.5）：挂在物流费上，按「触发条件 × 计算方式」框架承载——
 * 领星 17 类系统附加费（燃油/住宅/偏远/超大/旺季等）都是本框架的预置组合，引擎不按类名分支。
 * 家族能力：生效日期窗（SurchargeWindow）、互斥组（mutexGroup + 组级裁决方式）、
 * 燃油外挂费率（rateSource=EXTERNAL + 费率表 + 折扣系数）、税费类目（category=TAX + 三基数/省州表）。
 */
@Entity
@Table(name = "bl_freight_surcharge")
public class FreightSurcharge extends BaseEntity {

    /** 类目：一般附加费 / 燃油 / 税费（税费按附加费处理、不单设税费层，决策 D0005）。 */
    public enum Category { GENERAL, FUEL, TAX }

    /** 计算方式：固定金额（/票）/ 按重量（/单位重 × 计费重）/ 按比例（× 基数）。 */
    public enum CalcType { FIXED, PER_WEIGHT, PERCENT }

    /** 触发条件：全部（每票必收）/ 按地址类型区分（住宅/商业分别定价）。 */
    public enum ConditionType { ALL, ADDRESS_TYPE }

    /** 比例基数：仅基础运费 / 运费（含附加费）/ 运费（含附加费+燃油）/ 基础运费（税费）/ 保险金额。 */
    public enum PercentBase { BASE_FREIGHT, FREIGHT_INCL_SURCHARGES, FREIGHT_INCL_SURCHARGES_AND_FUEL, INSURED_AMOUNT }

    /** 燃油费率来源：固定费率 / 外挂费率（费率表当期值 × 折扣系数）。 */
    public enum RateSource { FIXED, EXTERNAL }

    /** 互斥组裁决：取大（收金额最高者）/ 优先级（收组内序号最小的命中项）。 */
    public enum MutexMode { MAX_AMOUNT, PRIORITY }

    @Column(name = "freight_id", nullable = false)
    private Long freightId;

    @Column(nullable = false, length = 128)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Category category = Category.GENERAL;

    @Enumerated(EnumType.STRING)
    @Column(name = "calc_type", nullable = false, length = 16)
    private CalcType calcType = CalcType.FIXED;

    /** FIXED 的金额（/票）；PER_WEIGHT 的单价（/单位重）。 */
    @Column(precision = 19, scale = 4)
    private BigDecimal amount;

    /** PERCENT 的比例（百分数，如 29 表示 29%）；TAX 百分比形态的默认比例（省州未命中时回退，TC-WP08-041）。 */
    @Column(name = "rate_pct", precision = 19, scale = 6)
    private BigDecimal ratePct;

    @Enumerated(EnumType.STRING)
    @Column(name = "pct_base", length = 40)
    private PercentBase pctBase;

    @Enumerated(EnumType.STRING)
    @Column(name = "condition_type", nullable = false, length = 16)
    private ConditionType conditionType = ConditionType.ALL;

    /** 地址类型区分时的住宅价（条件 = ADDRESS_TYPE 时用，替代 amount）。 */
    @Column(name = "residential_amount", precision = 19, scale = 4)
    private BigDecimal residentialAmount;

    /** 地址类型区分时的商业价。 */
    @Column(name = "commercial_amount", precision = 19, scale = 4)
    private BigDecimal commercialAmount;

    /**
     * 「计算燃油」标记（批次 V 口径）：勾选后本项参与燃油计费体系——
     * 保存时若所属物流费无任何燃油规则（无 FUEL 类附加费），拦截保存（TC-WP08-025）。
     */
    @Column(name = "calc_fuel", nullable = false)
    private boolean calcFuel;

    /** 互斥组名（同物流费内同名成组；空 = 不入组、按叠加语义计费）。 */
    @Column(name = "mutex_group", length = 64)
    private String mutexGroup;

    /** 组内序号（优先级裁决时取最小者）。 */
    @Column(name = "mutex_seq")
    private Integer mutexSeq;

    /**
     * 本项携带的最低计费重（规格 §7.4，补丁 P0005；可空 = 不携带）：本项命中时在计费重管线 ② 生效——
     * 互斥组场景以裁决胜出项携带值为准，被裁项不生效（美系 AHS 类附加的核心机制）。
     * 只改写计费重下限，不改变本项金额计算（金额层与计费重层互不改写，见规格 §7.4 注）。
     */
    @Column(name = "min_billing_weight", precision = 12, scale = 3)
    private BigDecimal minBillingWeight;

    /** 组级裁决方式（组内各项须一致，保存时校验）。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "mutex_mode", length = 16)
    private MutexMode mutexMode;

    /** 燃油费率来源（category=FUEL 时有效）。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "rate_source", length = 16)
    private RateSource rateSource;

    /** 外挂费率表（rateSource=EXTERNAL 时）。 */
    @Column(name = "rate_table_id")
    private Long rateTableId;

    /** 折扣系数（按物流费/渠道配置，如官网费率打八折 = 0.8）。 */
    @Column(name = "discount_factor", precision = 19, scale = 6)
    private BigDecimal discountFactor;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(nullable = false)
    private boolean enabled = true;

    public Long getFreightId() { return freightId; }
    public void setFreightId(Long v) { this.freightId = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public Category getCategory() { return category; }
    public void setCategory(Category v) { this.category = v; }
    public CalcType getCalcType() { return calcType; }
    public void setCalcType(CalcType v) { this.calcType = v; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal v) { this.amount = v; }
    public BigDecimal getRatePct() { return ratePct; }
    public void setRatePct(BigDecimal v) { this.ratePct = v; }
    public PercentBase getPctBase() { return pctBase; }
    public void setPctBase(PercentBase v) { this.pctBase = v; }
    public ConditionType getConditionType() { return conditionType; }
    public void setConditionType(ConditionType v) { this.conditionType = v; }
    public BigDecimal getResidentialAmount() { return residentialAmount; }
    public void setResidentialAmount(BigDecimal v) { this.residentialAmount = v; }
    public BigDecimal getCommercialAmount() { return commercialAmount; }
    public void setCommercialAmount(BigDecimal v) { this.commercialAmount = v; }
    public boolean isCalcFuel() { return calcFuel; }
    public void setCalcFuel(boolean v) { this.calcFuel = v; }
    public String getMutexGroup() { return mutexGroup; }
    public void setMutexGroup(String v) { this.mutexGroup = v; }
    public Integer getMutexSeq() { return mutexSeq; }
    public void setMutexSeq(Integer v) { this.mutexSeq = v; }
    public BigDecimal getMinBillingWeight() { return minBillingWeight; }
    public void setMinBillingWeight(BigDecimal v) { this.minBillingWeight = v; }
    public MutexMode getMutexMode() { return mutexMode; }
    public void setMutexMode(MutexMode v) { this.mutexMode = v; }
    public RateSource getRateSource() { return rateSource; }
    public void setRateSource(RateSource v) { this.rateSource = v; }
    public Long getRateTableId() { return rateTableId; }
    public void setRateTableId(Long v) { this.rateTableId = v; }
    public BigDecimal getDiscountFactor() { return discountFactor; }
    public void setDiscountFactor(BigDecimal v) { this.discountFactor = v; }
    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int v) { this.sortOrder = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
}
