package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 转运单行（单行多箱）：原始行不可删（TC-WP05-014 正确约束保留）——本行无删除路径。
 * feeTrace 字段为计费留痕（TC-WP05-012）：出库时记录拣货计费基数与实际换标件数，
 * 金额计算属 WP-07，本包只落基数事实、不生成费用单（规格 §5.5）。
 */
@Entity
@Table(name = "out_transshipment_line")
public class TransshipmentLine extends BaseEntity {

    public enum Status { PENDING_RECEIPT, RECEIVING, RECEIVED, SHIPPED }

    @Column(nullable = false)
    private Long transshipmentOrderId;

    @Column(nullable = false)
    private Long productId;

    @Column(nullable = false, length = 64)
    private String sku;

    /** 本行箱数（预报）。 */
    @Column(nullable = false)
    private int boxCount;

    @Column(nullable = false)
    private int receivedBoxCount;

    /** 实际换标件数（出库时登记，贴换标费按实际件数计——TC-WP05-012 / TC-WP07-012 的事实基数）。 */
    @Column(nullable = false)
    private int relabelQty;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.PENDING_RECEIPT;

    /** 计费留痕：出库时写入的基数说明（箱重档位基数、换标件数、散箱标记），金额由 WP-07 计算。 */
    @Column(length = 512)
    private String feeTraceNote;

    public Long getTransshipmentOrderId() { return transshipmentOrderId; }
    public void setTransshipmentOrderId(Long v) { this.transshipmentOrderId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public String getSku() { return sku; }
    public void setSku(String v) { this.sku = v; }
    public int getBoxCount() { return boxCount; }
    public void setBoxCount(int v) { this.boxCount = v; }
    public int getReceivedBoxCount() { return receivedBoxCount; }
    public void setReceivedBoxCount(int v) { this.receivedBoxCount = v; }
    public int getRelabelQty() { return relabelQty; }
    public void setRelabelQty(int v) { this.relabelQty = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public String getFeeTraceNote() { return feeTraceNote; }
    public void setFeeTraceNote(String v) { this.feeTraceNote = v; }
}
