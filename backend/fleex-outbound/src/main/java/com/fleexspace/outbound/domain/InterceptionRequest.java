package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 截单单（规格 §5.3 / §10.1「截单（各阶段）」落点）：OMS 发起 → 落 WMS 截单处理队列 →
 * WMS 确认（直接取消 / 回库上架）或拒绝（订单继续出库）。
 * 任何截单单都必须有终态路径（COMPLETED / REJECTED），不允许出现领星批次 B 的
 * 「处理中永久冻结」孤儿状态：本单是队列、责任与出清路径的唯一载体。
 */
@Entity
@Table(name = "out_interception_request")
public class InterceptionRequest extends BaseEntity {

    /** 发起截单时订单所处阶段（决定 WMS 处置路径）。 */
    public enum Stage {
        /** 已提交待处理、未入波次：货未动，确认即直接取消。 */
        PRE_WAVE,
        /** 已入波次未拣货完成：须移出波次并回库上架。 */
        IN_WAVE,
        /** 已拣货（待复核）：货已离架，须回库上架。 */
        PICKED,
        /** 已打包待出库：须拆包回库上架。 */
        PACKED
    }

    public enum Status { REQUESTED, COMPLETED, REJECTED, CANCELLED }

    /** 完成方式（COMPLETED 时必填）：直接取消（货未动）/ 回库上架（货已动）。 */
    public enum CompletionMode { DIRECT_CANCEL, RETURN_TO_STOCK }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long outboundOrderId;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Stage stage;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.REQUESTED;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private CompletionMode completionMode;

    /** 回库上架单号（RETURN_TO_STOCK 时回填，入口跳转凭据——领星坏死点之一是跳错单号，复刻须精确关联）。 */
    @Column(length = 32)
    private String returnToStockDocNo;

    /** 客户发起原因（可空）。 */
    @Column(length = 512)
    private String reason;

    /** WMS 拒绝原因（REJECTED 时必填，OMS 可见）。 */
    @Column(length = 512)
    private String rejectReason;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getOutboundOrderId() { return outboundOrderId; }
    public void setOutboundOrderId(Long v) { this.outboundOrderId = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Stage getStage() { return stage; }
    public void setStage(Stage v) { this.stage = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public CompletionMode getCompletionMode() { return completionMode; }
    public void setCompletionMode(CompletionMode v) { this.completionMode = v; }
    public String getReturnToStockDocNo() { return returnToStockDocNo; }
    public void setReturnToStockDocNo(String v) { this.returnToStockDocNo = v; }
    public String getReason() { return reason; }
    public void setReason(String v) { this.reason = v; }
    public String getRejectReason() { return rejectReason; }
    public void setRejectReason(String v) { this.rejectReason = v; }
}
