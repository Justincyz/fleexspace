package com.fleexspace.inventory.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDateTime;

/**
 * 库存流水（规格 §4.2）：一切库存增减必有流水，且锁定/释放同样落流水
 * （领星原行为不记锁定流水，批次 B §B1 标注为缺陷，复刻修正，见 TC-WP03-002）。
 * 次品的生成/销毁/处置与正品出入库同为一等流水类型（复核 F4，规格 §6.1）：
 * 账本与统计同源于本表，任何期间统计不得算出负期末。
 * before/after 三维快照（total/available/locked）保证流水可独立重演账本。
 * 时间双存：occurred_at 为 UTC（规格 §2.3），warehouse_local_time 为仓库时区作业时间（§4.2 warehouse_tz_time）。
 */
@Entity
@Table(name = "inv_inventory_transaction")
public class InventoryTransaction extends BaseEntity {

    public enum TxType {
        /** 上架入库（正品） */
        PUTAWAY_IN,
        /** 次品生成（退件清点等落次品） */
        DEFECTIVE_IN,
        /** 锁定（可用 → 锁定） */
        LOCK,
        /** 释放锁定（锁定 → 可用：截单/取消/异常自动释放） */
        RELEASE,
        /** 出库扣减（锁定 → 出仓，出库完成时点） */
        DEDUCT_OUT,
        /** 移库出（源行） */
        TRANSFER_OUT,
        /** 移库入（目标行） */
        TRANSFER_IN,
        /** 库存调整 */
        ADJUST,
        /** 盘亏出库 */
        STOCKTAKE_LOSS,
        /** 盘盈入库 */
        STOCKTAKE_GAIN,
        /** 次品销毁 */
        DEFECTIVE_DESTROY,
        /** 次品处置（退回/转售等出仓处理） */
        DEFECTIVE_DISPOSE
    }

    @Column(name = "inventory_id", nullable = false)
    private Long inventoryId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private TxType type;

    @Column(name = "doc_type", length = 32)
    private String docType;

    @Column(name = "doc_no", length = 64)
    private String docNo;

    @Column(name = "delta_total", nullable = false)
    private int deltaTotal;

    @Column(name = "delta_available", nullable = false)
    private int deltaAvailable;

    @Column(name = "delta_locked", nullable = false)
    private int deltaLocked;

    @Column(name = "before_total", nullable = false)
    private int beforeTotal;

    @Column(name = "before_available", nullable = false)
    private int beforeAvailable;

    @Column(name = "before_locked", nullable = false)
    private int beforeLocked;

    @Column(name = "after_total", nullable = false)
    private int afterTotal;

    @Column(name = "after_available", nullable = false)
    private int afterAvailable;

    @Column(name = "after_locked", nullable = false)
    private int afterLocked;

    @Column(length = 64)
    private String operator;

    /** 留痕备注（如异常自动释放的异常原因，F1） */
    @Column(length = 512)
    private String remark;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    /** 仓库时区作业时间（WMS 展示口径，规格 §2.3） */
    @Column(name = "warehouse_local_time")
    private LocalDateTime warehouseLocalTime;

    public Long getInventoryId() { return inventoryId; }
    public void setInventoryId(Long inventoryId) { this.inventoryId = inventoryId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long warehouseId) { this.warehouseId = warehouseId; }
    public Long getProductId() { return productId; }
    public void setProductId(Long productId) { this.productId = productId; }
    public TxType getType() { return type; }
    public void setType(TxType type) { this.type = type; }
    public String getDocType() { return docType; }
    public void setDocType(String docType) { this.docType = docType; }
    public String getDocNo() { return docNo; }
    public void setDocNo(String docNo) { this.docNo = docNo; }
    public int getDeltaTotal() { return deltaTotal; }
    public void setDeltaTotal(int deltaTotal) { this.deltaTotal = deltaTotal; }
    public int getDeltaAvailable() { return deltaAvailable; }
    public void setDeltaAvailable(int deltaAvailable) { this.deltaAvailable = deltaAvailable; }
    public int getDeltaLocked() { return deltaLocked; }
    public void setDeltaLocked(int deltaLocked) { this.deltaLocked = deltaLocked; }
    public int getBeforeTotal() { return beforeTotal; }
    public void setBeforeTotal(int v) { this.beforeTotal = v; }
    public int getBeforeAvailable() { return beforeAvailable; }
    public void setBeforeAvailable(int v) { this.beforeAvailable = v; }
    public int getBeforeLocked() { return beforeLocked; }
    public void setBeforeLocked(int v) { this.beforeLocked = v; }
    public int getAfterTotal() { return afterTotal; }
    public void setAfterTotal(int v) { this.afterTotal = v; }
    public int getAfterAvailable() { return afterAvailable; }
    public void setAfterAvailable(int v) { this.afterAvailable = v; }
    public int getAfterLocked() { return afterLocked; }
    public void setAfterLocked(int v) { this.afterLocked = v; }
    public String getOperator() { return operator; }
    public void setOperator(String operator) { this.operator = operator; }
    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }
    public Instant getOccurredAt() { return occurredAt; }
    public void setOccurredAt(Instant occurredAt) { this.occurredAt = occurredAt; }
    public LocalDateTime getWarehouseLocalTime() { return warehouseLocalTime; }
    public void setWarehouseLocalTime(LocalDateTime v) { this.warehouseLocalTime = v; }
}
