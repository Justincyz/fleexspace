package com.fleexspace.inventory.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.LocalDate;

/**
 * 移库单（规格 §4.3 / §5.8）：复刻按两段式实现——创建即进入 IN_TRANSIT（在途量由本单承载，
 * 不在任何库存行的可用量里，不得被下单锁定、不得双算，见 TC-WP03-007）；
 * 完成时才落目标库位行，质量由目标库区类型决定（正品区↔次品区移库即属性转换，TC-WP03-006）。
 * 领星原行为「创建即执行、无在途状态」为实测缺陷，复刻不照抄。
 * 批次号（上架日期）随货走，移库不改变。
 */
@Entity
@Table(name = "inv_transfer_order")
public class TransferOrder extends BaseEntity {

    public enum Status {
        /** 在途（已离源库位、未落目标库位） */
        IN_TRANSIT,
        /** 已完成（已落目标库位） */
        COMPLETED,
        /** 已取消（深挖十七轮 §143：在途量全量退回源行，终态） */
        CANCELLED
    }

    @Column(name = "from_inventory_id", nullable = false)
    private Long fromInventoryId;

    @Column(name = "to_location_id", nullable = false)
    private Long toLocationId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    /** 批次号快照（= 源行上架日期） */
    @Column(name = "batch_no", nullable = false)
    private LocalDate batchNo;

    /** 失效日期快照（随批次走） */
    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_quality", nullable = false, length = 16)
    private Inventory.Quality fromQuality;

    /** 目标质量：由目标库区类型在创建时定死 */
    @Enumerated(EnumType.STRING)
    @Column(name = "to_quality", nullable = false, length = 16)
    private Inventory.Quality toQuality;

    @Column(nullable = false)
    private int qty;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.IN_TRANSIT;

    @Column(name = "doc_no", length = 64)
    private String docNo;

    public Long getFromInventoryId() { return fromInventoryId; }
    public void setFromInventoryId(Long v) { this.fromInventoryId = v; }
    public Long getToLocationId() { return toLocationId; }
    public void setToLocationId(Long v) { this.toLocationId = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long warehouseId) { this.warehouseId = warehouseId; }
    public Long getProductId() { return productId; }
    public void setProductId(Long productId) { this.productId = productId; }
    public LocalDate getBatchNo() { return batchNo; }
    public void setBatchNo(LocalDate batchNo) { this.batchNo = batchNo; }
    public LocalDate getExpiryDate() { return expiryDate; }
    public void setExpiryDate(LocalDate expiryDate) { this.expiryDate = expiryDate; }
    public Inventory.Quality getFromQuality() { return fromQuality; }
    public void setFromQuality(Inventory.Quality v) { this.fromQuality = v; }
    public Inventory.Quality getToQuality() { return toQuality; }
    public void setToQuality(Inventory.Quality v) { this.toQuality = v; }
    public int getQty() { return qty; }
    public void setQty(int qty) { this.qty = qty; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getDocNo() { return docNo; }
    public void setDocNo(String docNo) { this.docNo = docNo; }
}
