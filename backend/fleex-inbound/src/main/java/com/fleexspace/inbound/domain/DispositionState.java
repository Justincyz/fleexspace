package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 核查处置状态（D0010 定案，用户 2026-12-08 细化口径）：处置是<b>动态可扩展的状态集</b>——
 * 状态为租户级配置数据（本表），可新增，<b>不写死枚举</b>；写死的只有落点动作类型
 * （ActionType，执行语义集合）与适用部分（TargetPart）。每个状态绑定三件事：
 * ① 落点动作 actionType；② 去向口径 destinationRequired（返修/弃置须留去向，异常必有落点）；
 * ③ 计费动作标识 billingAction（计费事实按状态发出，价格表按标识配置费用项）。
 * 初始内置三态（DispositionStateService 种子）：BRAND_NEW 全新入库 / REPAIR_RETURN 返修商家 /
 * DISPOSE 弃置。code / actionType / targetPart 建后不可变（变更执行语义会污染历史留痕），
 * name / billingAction / destinationRequired / sortOrder / enabled 可改；内置态不可删除
 * （本包不提供删除入口，停用走 enabled=false）。
 *
 * <p><b>适用面（Scope，异常件处置数据驱动化包新增）</b>：同一配置集服务两个处置面——
 * RETURN_LINE 退货行/次品核查面（上文三态属此面）与 EXCEPTION_PARCEL 仓库现场异常件面
 * （内置四态 EXC_TO_DEFECTIVE / EXC_RETURNED / EXC_DISPOSE / EXC_RESTORED，承接原
 * ExceptionParcel.Disposition 写死枚举）。两面按 scope 分子集选用、互不串扰：执行入口
 * 解析状态后先核 scope，不符即原文拦截。异常件无正/次品清点分流，其面状态 targetPart
 * 固定 DEFECTIVE（建态校验）。</p>
 */
@Entity
@Table(name = "in_disposition_state")
public class DispositionState extends BaseEntity {

    /** 落点动作类型（固定集合，状态可增、动作不增——新动作须走代码+规格流程）。 */
    public enum ActionType {
        /** 入库正品区（正品上架）。 */
        PUTAWAY_POSITIVE,
        /** 入库次品区（次品上架）。 */
        PUTAWAY_DEFECTIVE,
        /** 返修出仓：退回商家返修，出仓留痕去向（规格 §5.4「退回出库」的执行落点）。 */
        RETURN_TO_MERCHANT,
        /** 弃置出仓：未入账走销毁三段、已入账走弃置单，落 DEFECTIVE_DISPOSE 流水。 */
        DISPOSE,
        /**
         * 移除异常恢复（异常件面专属）：现场件经复核无碍、移除异常标记回原流程——
         * 包裹从未入账，不产生库存流水与出仓单据，关闭本身即落点（留痕在异常件动作流水）。
         * 仅 EXCEPTION_PARCEL 面可选用（建态校验拦截退货面选用）。
         */
        RESTORE
    }

    /** 适用部分：清点分流的正品部分 / 次品部分（异常件面无分流，固定 DEFECTIVE）。 */
    public enum TargetPart { GOOD, DEFECTIVE }

    /** 适用面：退货行/次品核查面 / 仓库现场异常件面（两面子集互不串扰，见类注）。 */
    public enum Scope { RETURN_LINE, EXCEPTION_PARCEL }

    @Column(nullable = false, length = 32)
    private String code;

    @Column(nullable = false, length = 64)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private ActionType actionType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private TargetPart targetPart;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Scope scope = Scope.RETURN_LINE;

    /** 计费动作标识（费用项 DISPOSITION_QTY / DISPOSED_QTY 按此命中）；为空 = 该状态不单独发出计费事实。 */
    @Column(length = 32)
    private String billingAction;

    @Column(nullable = false)
    private boolean destinationRequired;

    @Column(nullable = false)
    private boolean builtIn;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(nullable = false)
    private int sortOrder;

    public String getCode() { return code; }
    public void setCode(String v) { this.code = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public ActionType getActionType() { return actionType; }
    public void setActionType(ActionType v) { this.actionType = v; }
    public TargetPart getTargetPart() { return targetPart; }
    public void setTargetPart(TargetPart v) { this.targetPart = v; }
    public Scope getScope() { return scope; }
    public void setScope(Scope v) { this.scope = v; }
    public String getBillingAction() { return billingAction; }
    public void setBillingAction(String v) { this.billingAction = v; }
    public boolean isDestinationRequired() { return destinationRequired; }
    public void setDestinationRequired(boolean v) { this.destinationRequired = v; }
    public boolean isBuiltIn() { return builtIn; }
    public void setBuiltIn(boolean v) { this.builtIn = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int v) { this.sortOrder = v; }
}
