package com.fleexspace.inventory.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 锁定明细（规格 §6.2）：一笔出库单在每个被锁库存行上留一条明细，
 * 支撑按单释放（截单/取消/异常）与按单扣减（出库完成）的精确落点。
 * 账本 qty_locked 恒等于该行 ACTIVE 明细之和（由 InventoryService 单点维护）。
 */
@Entity
@Table(name = "inv_inventory_lock")
public class InventoryLock extends BaseEntity {

    public enum Status {
        /** 生效中 */
        ACTIVE,
        /** 已释放（截单/取消/异常自动释放） */
        RELEASED,
        /** 已扣减（出库完成） */
        DEDUCTED
    }

    @Column(name = "inventory_id", nullable = false)
    private Long inventoryId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "doc_type", length = 32)
    private String docType;

    @Column(name = "doc_no", nullable = false, length = 64)
    private String docNo;

    @Column(nullable = false)
    private int qty;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.ACTIVE;

    /** 异常自动释放时记录异常原因（F1 留痕）；普通释放为空 */
    @Column(name = "release_reason", length = 512)
    private String releaseReason;

    public Long getInventoryId() { return inventoryId; }
    public void setInventoryId(Long inventoryId) { this.inventoryId = inventoryId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long warehouseId) { this.warehouseId = warehouseId; }
    public Long getProductId() { return productId; }
    public void setProductId(Long productId) { this.productId = productId; }
    public String getDocType() { return docType; }
    public void setDocType(String docType) { this.docType = docType; }
    public String getDocNo() { return docNo; }
    public void setDocNo(String docNo) { this.docNo = docNo; }
    public int getQty() { return qty; }
    public void setQty(int qty) { this.qty = qty; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getReleaseReason() { return releaseReason; }
    public void setReleaseReason(String releaseReason) { this.releaseReason = releaseReason; }
}
