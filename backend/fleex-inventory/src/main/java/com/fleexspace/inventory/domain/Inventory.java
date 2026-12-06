package com.fleexspace.inventory.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.Check;

import java.time.LocalDate;

/**
 * 库存账本行（规格 §4.2 / §6.1）：粒度 = 客户 × 仓库 × 产品 × 库位 × 批次 × 质量。
 * 恒等式 总库存 = 可用 + 锁定（不含在途）由 DB CHECK 约束兜底，任何代码路径不得破坏；
 * 批次号 = 上架日期；按仓独立记账；次品独立行记账且不可被出库锁定。
 * stocktakeId 非空 = 该行处于盘点冻结中（规格 §5.8 复刻正置：盘点冻结范围内出库）。
 */
@Entity
@Table(name = "inv_inventory",
        uniqueConstraints = @UniqueConstraint(columnNames = {
                "tenant_id", "customer_id", "warehouse_id", "product_id", "location_id", "batch_no", "quality"}))
@Check(constraints = "qty_total = qty_available + qty_locked"
        + " AND qty_available >= 0 AND qty_locked >= 0 AND qty_in_transit >= 0")
public class Inventory extends BaseEntity {

    public enum Quality {
        /** 正品 */
        POSITIVE,
        /** 次品 */
        DEFECTIVE
    }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "location_id", nullable = false)
    private Long locationId;

    /** 批次号 = 上架日期（规格 §6.1） */
    @Column(name = "batch_no", nullable = false)
    private LocalDate batchNo;

    /** 失效日期（FIFO 第一排序键，可空） */
    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Quality quality = Quality.POSITIVE;

    @Column(name = "qty_total", nullable = false)
    private int qtyTotal = 0;

    @Column(name = "qty_available", nullable = false)
    private int qtyAvailable = 0;

    @Column(name = "qty_locked", nullable = false)
    private int qtyLocked = 0;

    /** 在途（入库在途等）：不计入恒等式（规格 §6.1） */
    @Column(name = "qty_in_transit", nullable = false)
    private int qtyInTransit = 0;

    /** 盘点冻结标记：非空 = 正在被该盘点单冻结（冻结出库，见 StocktakeOrder） */
    @Column(name = "stocktake_id")
    private Long stocktakeId;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long warehouseId) { this.warehouseId = warehouseId; }
    public Long getProductId() { return productId; }
    public void setProductId(Long productId) { this.productId = productId; }
    public Long getLocationId() { return locationId; }
    public void setLocationId(Long locationId) { this.locationId = locationId; }
    public LocalDate getBatchNo() { return batchNo; }
    public void setBatchNo(LocalDate batchNo) { this.batchNo = batchNo; }
    public LocalDate getExpiryDate() { return expiryDate; }
    public void setExpiryDate(LocalDate expiryDate) { this.expiryDate = expiryDate; }
    public Quality getQuality() { return quality; }
    public void setQuality(Quality quality) { this.quality = quality; }
    public int getQtyTotal() { return qtyTotal; }
    public void setQtyTotal(int qtyTotal) { this.qtyTotal = qtyTotal; }
    public int getQtyAvailable() { return qtyAvailable; }
    public void setQtyAvailable(int qtyAvailable) { this.qtyAvailable = qtyAvailable; }
    public int getQtyLocked() { return qtyLocked; }
    public void setQtyLocked(int qtyLocked) { this.qtyLocked = qtyLocked; }
    public int getQtyInTransit() { return qtyInTransit; }
    public void setQtyInTransit(int qtyInTransit) { this.qtyInTransit = qtyInTransit; }
    public Long getStocktakeId() { return stocktakeId; }
    public void setStocktakeId(Long stocktakeId) { this.stocktakeId = stocktakeId; }
}
