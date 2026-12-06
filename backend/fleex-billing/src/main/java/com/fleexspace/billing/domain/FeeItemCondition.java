package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 费用项条件（规格 §7.2）：条件变量 ≤3 个、同规则内 AND 关系。
 * 条件字段必须与单据可录入字段一一对应——无录入字段的字段保存时被死规则校验拦截
 * （领星整柜卸货费教训：装柜方式无录入入口、AND 永假，批次 K 定论，TC-WP07-011）。
 * 字段可录入性由 BillableFieldRegistry 维护。
 */
@Entity
@Table(name = "bl_fee_item_condition")
public class FeeItemCondition extends BaseEntity {

    /** 可计费条件字段（值域与单据事实 FeeFacts 对应）。 */
    public enum Field {
        /** 到仓方式（InboundOrder.arrivalType） */
        ARRIVAL_TYPE,
        /** 装柜方式（InboundOrder.loadingType，WP-07 补录入字段后可达） */
        LOADING_TYPE,
        /** 物流渠道代码（OutboundOrder.channelCode） */
        CHANNEL_CODE,
        /** 渠道类型（OutboundOrder.channelType） */
        CHANNEL_TYPE,
        /** 最重单件 SKU 重量（kg） */
        MAX_SKU_WEIGHT_KG,
        /** 最重单件 SKU 重量（lb） */
        MAX_SKU_WEIGHT_LB,
        /** 是否有换标作业记录（触发凭证，TC-WP07-013） */
        HAS_RELABEL_WORK,
        /** 柜号——单据无此录入字段，注册表标记不可达，保存必被死规则校验拦截（演示口径） */
        CONTAINER_NO
    }

    public enum Operator { EQ, NE, GT, GTE, LT, LTE }

    @Column(name = "rule_id", nullable = false)
    private Long ruleId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Field field;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private Operator operator = Operator.EQ;

    @Column(nullable = false, length = 128)
    private String value;

    public Long getRuleId() { return ruleId; }
    public void setRuleId(Long v) { this.ruleId = v; }
    public Field getField() { return field; }
    public void setField(Field v) { this.field = v; }
    public Operator getOperator() { return operator; }
    public void setOperator(Operator v) { this.operator = v; }
    public String getValue() { return value; }
    public void setValue(String v) { this.value = v; }
}
