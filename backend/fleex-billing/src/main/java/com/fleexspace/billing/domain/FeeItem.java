package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;

/**
 * 费用项（计费项）主数据（规格 §4.4 / §7.2）：一行费用项 = 计费变量（1 个）× 条件变量（≤3 个，AND、多行命中叠加）× 分档价格。
 * 规则行见 FeeItemRule / FeeItemCondition / FeeItemTier。
 * 适用渠道必填非空（F14 定论）：「全部渠道」为显式取值 ALL_CHANNELS，不得以空数组表示（保存时校验拦截）。
 * 包材费不设费率入口（复核 F2）：分类枚举中没有包材类目，产品包材绑定仅作耗材管理、不产生费用（TC-WP07-022）。
 */
@Entity
@Table(name = "bl_fee_item")
public class FeeItem extends BaseEntity {

    /** 全部渠道的显式取值（F14：不得以空集合表示全渠道）。 */
    public static final String ALL_CHANNELS = "ALL_CHANNELS";

    public enum Category {
        /** 入库操作费（上架完成时计费） */
        INBOUND_OPERATION,
        /** 出库操作费（出库完成时计费，可按渠道区分） */
        OUTBOUND_OPERATION,
        /** 退件处理类费用项（退件处理完成时计费，条件费用须有触发凭证） */
        RETURN_OPERATION,
        /** 增值服务：不绑方案、全方案默认适用，在费用单「手动调整」时勾选计费，不自动计费 */
        VALUE_ADDED
    }

    public enum CalcVariable {
        /** 件数（产品件数合计） */
        QTY,
        /** 箱数（到仓箱数合计） */
        BOX_QTY,
        /** 合格箱数：单箱重量 ≤ boxWeightLimitLb 的箱数（散货卸货费口径，批次 I-02） */
        ELIGIBLE_BOX_QTY,
        /** SKU 种数（ distinct 产品数，超 SKU 上架费口径，批次 I-02） */
        SKU_KIND_COUNT,
        /** 票总重（按 weightUnit / weightBasis 取值后落档） */
        TICKET_WEIGHT,
        /** 最重单件 SKU 重量（超重附加分档用） */
        MAX_SKU_WEIGHT,
        /** 实际换标件数（以换标作业记录为准，TC-WP07-012） */
        RELABEL_QTY,
        /** 清点件数（退件正品+次品清点合计） */
        COUNTED_QTY,
        /** 弃置件数（核查后不可入库、走弃置路径的件数，D0010：与入库路径分开计费；DISPOSE 态专用别名） */
        DISPOSED_QTY,
        /** 按处置状态计费（D0010 数据化口径）：计费量 = 事实中本费用项 dispositionAction 标识对应的处置量，自定义处置状态经此变量接入计费 */
        DISPOSITION_QTY,
        /** 票（每单据 1） */
        TICKET
    }

    public enum PricingMode {
        /** 单价 × 计费量 */
        PER_UNIT,
        /** 每票固定额（落档价即每票金额） */
        FLAT_PER_TICKET
    }

    public enum WeightUnit { KG, LB }

    public enum WeightBasis {
        /** 实重 */
        ACTUAL,
        /** 实重与体积重取大（操作费分档必须真正兑现，规格 §7.2 修正口径，TC-WP07-009） */
        MAX_ACTUAL_VOLUMETRIC
    }

    @Column(nullable = false, length = 128)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Category category;

    @Enumerated(EnumType.STRING)
    @Column(name = "calc_variable", nullable = false, length = 24)
    private CalcVariable calcVariable;

    /** 计费动作标识（calcVariable = DISPOSITION_QTY 时必填）：命中处置状态 billingAction 相同的事实量。 */
    @Column(name = "disposition_action", length = 32)
    private String dispositionAction;

    @Enumerated(EnumType.STRING)
    @Column(name = "pricing_mode", nullable = false, length = 16)
    private PricingMode pricingMode = PricingMode.PER_UNIT;

    @Enumerated(EnumType.STRING)
    @Column(name = "weight_unit", length = 8)
    private WeightUnit weightUnit = WeightUnit.KG;

    @Enumerated(EnumType.STRING)
    @Column(name = "weight_basis", length = 24)
    private WeightBasis weightBasis = WeightBasis.ACTUAL;

    /** 体积重除数（cm³/kg 口径，如 5000；weightBasis=MAX_ACTUAL_VOLUMETRIC 时生效）。 */
    @Column(name = "dim_divisor", precision = 19, scale = 4)
    private BigDecimal dimDivisor;

    /** ELIGIBLE_BOX_QTY 的单箱重量上限（lb，含等于）。 */
    @Column(name = "box_weight_limit_lb", precision = 19, scale = 4)
    private BigDecimal boxWeightLimitLb;

    /** 减免量：计费量先扣减免量再计价（领星操作费原生字段）。 */
    @Column(name = "free_qty", precision = 19, scale = 4)
    private BigDecimal freeQty = BigDecimal.ZERO;

    /** 最低收费（可空 = 不设下限；命中且金额 > 0 时生效）。 */
    @Column(name = "min_charge", precision = 19, scale = 4)
    private BigDecimal minCharge;

    /** 最高收费（可空 = 不设上限）。 */
    @Column(name = "max_charge", precision = 19, scale = 4)
    private BigDecimal maxCharge;

    /** 适用渠道（渠道代码集合；含 ALL_CHANNELS 表示全部渠道）。必填非空，保存时校验（F14）。 */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "bl_fee_item_channels", joinColumns = @JoinColumn(name = "fee_item_id"))
    @Column(name = "channel_code", length = 64)
    private Set<String> applicableChannels = new HashSet<>();

    @Column(nullable = false)
    private boolean enabled = true;

    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public Category getCategory() { return category; }
    public void setCategory(Category v) { this.category = v; }
    public CalcVariable getCalcVariable() { return calcVariable; }
    public void setCalcVariable(CalcVariable v) { this.calcVariable = v; }
    public String getDispositionAction() { return dispositionAction; }
    public void setDispositionAction(String v) { this.dispositionAction = v; }
    public PricingMode getPricingMode() { return pricingMode; }
    public void setPricingMode(PricingMode v) { this.pricingMode = v; }
    public WeightUnit getWeightUnit() { return weightUnit; }
    public void setWeightUnit(WeightUnit v) { this.weightUnit = v; }
    public WeightBasis getWeightBasis() { return weightBasis; }
    public void setWeightBasis(WeightBasis v) { this.weightBasis = v; }
    public BigDecimal getDimDivisor() { return dimDivisor; }
    public void setDimDivisor(BigDecimal v) { this.dimDivisor = v; }
    public BigDecimal getBoxWeightLimitLb() { return boxWeightLimitLb; }
    public void setBoxWeightLimitLb(BigDecimal v) { this.boxWeightLimitLb = v; }
    public BigDecimal getFreeQty() { return freeQty; }
    public void setFreeQty(BigDecimal v) { this.freeQty = v; }
    public BigDecimal getMinCharge() { return minCharge; }
    public void setMinCharge(BigDecimal v) { this.minCharge = v; }
    public BigDecimal getMaxCharge() { return maxCharge; }
    public void setMaxCharge(BigDecimal v) { this.maxCharge = v; }
    public Set<String> getApplicableChannels() { return applicableChannels; }
    public void setApplicableChannels(Set<String> v) { this.applicableChannels = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }

    /** 渠道是否适用：显式全渠道取值或集合包含该渠道代码。 */
    public boolean appliesToChannel(String channelCode) {
        if (applicableChannels.contains(ALL_CHANNELS)) {
            return true;
        }
        return channelCode != null && applicableChannels.contains(channelCode);
    }
}
