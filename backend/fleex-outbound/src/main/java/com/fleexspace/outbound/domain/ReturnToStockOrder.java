package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 回库上架单（规格 §5.3）：截单确认时自动生成，逐行记录货物回到哪个库位
 * （= 原锁定库位），是「货回库位、锁定释放」事务闭环的单据落点。
 * 生成即完成（回库动作与锁定释放在同一事务内执行），不存在悬空的中间态。
 */
@Entity
@Table(name = "out_return_to_stock_order")
public class ReturnToStockOrder extends BaseEntity {

    public enum Status { COMPLETED }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long interceptionRequestId;

    /** 截单单号（冗余留痕，跳转与对账凭据）。 */
    @Column(nullable = false, length = 32)
    private String interceptionDocNo;

    @Column(nullable = false)
    private Long outboundOrderId;

    @Column(nullable = false)
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.COMPLETED;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getInterceptionRequestId() { return interceptionRequestId; }
    public void setInterceptionRequestId(Long v) { this.interceptionRequestId = v; }
    public String getInterceptionDocNo() { return interceptionDocNo; }
    public void setInterceptionDocNo(String v) { this.interceptionDocNo = v; }
    public Long getOutboundOrderId() { return outboundOrderId; }
    public void setOutboundOrderId(Long v) { this.outboundOrderId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
