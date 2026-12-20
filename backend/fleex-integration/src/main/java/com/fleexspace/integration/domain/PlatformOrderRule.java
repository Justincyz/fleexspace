package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 平台订单规则（TC-WP10-012 / 规格 §11.1.5）：客户（OMS）级配置，
 * OMP 不代配（§11.1.5.5）。条件组 JSON 文本承载（同预警规则先例，
 * 条件维度全集见 PlatformOrderRuleService.Conditions）；动作仅三件套
 * ——发货仓库 + 物流渠道（三类面单页签级联）+ 自动审核，
 * 无拦截/暂扣动作（批次 W 实测口径保留）。
 * 优先级为列表序（拖拽排序，越靠上越高，无数字权重语义对外），
 * 命中语义按序首命中即止（规格推定口径，待确认项登记于 backend §116）。
 * 延时生效 0–24 小时：摄入命中先留痕，至 ruleDueAt 才运行动作。
 */
@Entity
@Table(name = "int_platform_order_rule")
public class PlatformOrderRule extends BaseEntity {

    /** 应用范围：满足条件（默认）/ 所有订单。 */
    public enum ApplyScope { CONDITIONS, ALL }

    /** 面单类型三页签（规格 §11.1.7）：平台面单/仓库面单/自上传面单。 */
    public enum LabelType { PLATFORM_LABEL, WAREHOUSE_LABEL, UPLOADED_LABEL }

    /** 发货方式：实测仅「一件代发」一档，其余值服务层明示拒绝不臆造。 */
    public enum DeliveryMode { DROP_SHIPPING }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(nullable = false)
    private boolean enabled = true;

    /** 列表序优先级（同客户内升序首命中；拖拽重排整体改写）。 */
    @Column(nullable = false)
    private int priority;

    /** 延时生效小时数 0–24（0 = 摄入即运行）。 */
    @Column(name = "delay_hours", nullable = false)
    private int delayHours;

    @Enumerated(EnumType.STRING)
    @Column(name = "apply_scope", nullable = false, length = 16)
    private ApplyScope applyScope = ApplyScope.CONDITIONS;

    /** 条件组 JSON（PlatformOrderRuleService.Conditions 序列化）。 */
    @Column(name = "conditions_json", length = 16384)
    private String conditionsJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "delivery_mode", nullable = false, length = 24)
    private DeliveryMode deliveryMode = DeliveryMode.DROP_SHIPPING;

    /** 动作：发货仓库（系统仓 id）。 */
    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    /** 动作：物流渠道编码（级联随仓库，渠道存在性由放行提交校验把关）。 */
    @Column(name = "channel_code", nullable = false, length = 64)
    private String channelCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "label_type", nullable = false, length = 24)
    private LabelType labelType = LabelType.WAREHOUSE_LABEL;

    /** 动作：自动审核（命中即触发放行链，校验不绕过）。 */
    @Column(name = "auto_audit", nullable = false)
    private boolean autoAudit;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
    public int getPriority() { return priority; }
    public void setPriority(int v) { this.priority = v; }
    public int getDelayHours() { return delayHours; }
    public void setDelayHours(int v) { this.delayHours = v; }
    public ApplyScope getApplyScope() { return applyScope; }
    public void setApplyScope(ApplyScope v) { this.applyScope = v; }
    public String getConditionsJson() { return conditionsJson; }
    public void setConditionsJson(String v) { this.conditionsJson = v; }
    public DeliveryMode getDeliveryMode() { return deliveryMode; }
    public void setDeliveryMode(DeliveryMode v) { this.deliveryMode = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getChannelCode() { return channelCode; }
    public void setChannelCode(String v) { this.channelCode = v; }
    public LabelType getLabelType() { return labelType; }
    public void setLabelType(LabelType v) { this.labelType = v; }
    public boolean isAutoAudit() { return autoAudit; }
    public void setAutoAudit(boolean v) { this.autoAudit = v; }
}
