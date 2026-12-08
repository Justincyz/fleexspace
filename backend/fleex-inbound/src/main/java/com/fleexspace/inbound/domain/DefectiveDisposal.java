package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 次品弃置单（D0010 两场景口径）：已入次品区库存经人工核查判定不可入库时，不经出库单
 * 离仓——以弃置单承接：申请（二次确认）→ 审批 → 执行（库存层 disposeDefective 出仓，
 * 落 DEFECTIVE_DISPOSE 一等流水，流水单据号 = 本单号）。弃置必有落点：弃置去向、
 * 申请人、审批人、关联库存行与执行生成的弃置费用单号全部落本单留痕，不留孤儿状态。
 * 未入账货物的弃置不在本单——走既有销毁三段链（退件/异常件，D0010 决定 3）。
 */
@Entity
@Table(name = "in_defective_disposal")
public class DefectiveDisposal extends BaseEntity {

    public enum Status { PENDING_APPROVAL, EXECUTED, REJECTED }

    @Column(nullable = false, length = 32)
    private String docNo;

    /** 被弃置的次品库存行（质量恒为 DEFECTIVE，申请时校验）。 */
    @Column(nullable = false)
    private Long inventoryId;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    @Column(nullable = false)
    private Long productId;

    /** 弃置前库存行所在库位（落点快照，执行后行量扣减、库位不变）。 */
    @Column(nullable = false)
    private Long locationId;

    @Column(nullable = false)
    private int qty;

    /** 弃置去向（如废弃物处理/销毁场/客户指定回收），申请时必填——弃置必有落点。 */
    @Column(nullable = false, length = 128)
    private String destination;

    @Column(length = 255)
    private String remark;

    @Column(nullable = false, length = 64)
    private String operator;

    @Column(length = 64)
    private String approver;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.PENDING_APPROVAL;

    @Column(nullable = false)
    private Instant requestedAt;

    @Column
    private Instant executedAt;

    /** 执行时生成的弃置费用单号（来源类型 DEFECTIVE_DISPOSAL，执行后回填）。 */
    @Column(length = 32)
    private String feeDocNo;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getInventoryId() { return inventoryId; }
    public void setInventoryId(Long v) { this.inventoryId = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public Long getLocationId() { return locationId; }
    public void setLocationId(Long v) { this.locationId = v; }
    public int getQty() { return qty; }
    public void setQty(int v) { this.qty = v; }
    public String getDestination() { return destination; }
    public void setDestination(String v) { this.destination = v; }
    public String getRemark() { return remark; }
    public void setRemark(String v) { this.remark = v; }
    public String getOperator() { return operator; }
    public void setOperator(String v) { this.operator = v; }
    public String getApprover() { return approver; }
    public void setApprover(String v) { this.approver = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public Instant getRequestedAt() { return requestedAt; }
    public void setRequestedAt(Instant v) { this.requestedAt = v; }
    public Instant getExecutedAt() { return executedAt; }
    public void setExecutedAt(Instant v) { this.executedAt = v; }
    public String getFeeDocNo() { return feeDocNo; }
    public void setFeeDocNo(String v) { this.feeDocNo = v; }
}
