package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 换标作业记录（TC-WP07-013 落点，规格 §5.4 处置指令「换标」/ §10.2 #9）：
 * 退件二次换标费等条件费用的<b>触发凭证</b>——领星原行为是未做任何换标动作也无条件
 * 双收换标费（批次 J §J2 坐实，缺陷）；复刻口径：无作业记录 → 事实层
 * relabelQty = 0 / hasRelabelWork = false，引擎自然不计；有已完成记录 →
 * 按<b>实际换标件数</b>（completedQty 合计）计（TC-WP07-012 同口径）。
 *
 * <p>作业面形态据 UI 界面记录 WMS 换标服务（/wms/returnGoods/rebrand）：
 * 页签 待处理 / 待拣货 / 处理中 / 已处理；「确认并开始处理」后变待拣货；
 * 拣货页有任务号（FRST…）；装箱页录换标信息（新 FNSKU / 换标总数量）后提交。
 * 本实体即该队列的单据本体：docNo 为任务号（FRST + 8 位流水），状态机与页签逐值对齐。</p>
 *
 * <p>落点与出清（异常必有落点）：记录恒绑定退件单 + 退件行 + 产品（来源可回查）；
 * 未完成记录是其行的未出清事项——该行正品部分在记录完成前不得上架
 * （ReturnService 守卫），记录唯一的出清路径是 complete（含实际件数 0 的核销完成：
 * 作业结论为无实际换标时以 0 完成，计费口径等同无作业，不产生凭证效力）。</p>
 */
@Entity
@Table(name = "in_relabel_work_record")
public class RelabelWorkRecord extends BaseEntity {

    /** 作业状态（与 WMS 换标服务页签逐值对齐：待处理/待拣货/处理中/已处理）。 */
    public enum Status { PENDING, TO_PICK, PROCESSING, COMPLETED }

    /** 任务号（FRST + 8 位流水，UI 界面记录拣货页任务号形态）。 */
    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long returnOrderId;

    @Column(nullable = false)
    private Long returnLineId;

    /** 货主客户（自退件单冗余，客户维度查询与计费事实组装免回查）。 */
    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    @Column(nullable = false)
    private Long productId;

    /** 换标目标 FNSKU（OMS FBA 退货表单「新FNSKU」录入项；作业建单时录入）。 */
    @Column(length = 64)
    private String newFnsku;

    /** 换标目标 FNSKU 条码（OMS FBA 退货表单「新FNSKU条码」录入项）。 */
    @Column(length = 64)
    private String newFnskuBarcode;

    /** 计划换标件数（OMS 表单「处理数量」口径；不得超过该行清点正品数）。 */
    @Column(nullable = false)
    private int plannedQty;

    /** 实际换标件数（完成时录入，0 ≤ completedQty ≤ plannedQty；计费触发量）。 */
    @Column(nullable = false)
    private int completedQty;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getReturnOrderId() { return returnOrderId; }
    public void setReturnOrderId(Long v) { this.returnOrderId = v; }
    public Long getReturnLineId() { return returnLineId; }
    public void setReturnLineId(Long v) { this.returnLineId = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public String getNewFnsku() { return newFnsku; }
    public void setNewFnsku(String v) { this.newFnsku = v; }
    public String getNewFnskuBarcode() { return newFnskuBarcode; }
    public void setNewFnskuBarcode(String v) { this.newFnskuBarcode = v; }
    public int getPlannedQty() { return plannedQty; }
    public void setPlannedQty(int v) { this.plannedQty = v; }
    public int getCompletedQty() { return completedQty; }
    public void setCompletedQty(int v) { this.completedQty = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
