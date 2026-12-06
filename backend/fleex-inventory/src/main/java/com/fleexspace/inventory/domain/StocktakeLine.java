package com.fleexspace.inventory.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 盘点行：盘点开始时冻结账面数（bookQty），提交时记实盘数与差异（diffQty = counted - book），
 * 即 TC-WP03-009 要求的「差异处理/审核留痕」在内核层的落点。
 */
@Entity
@Table(name = "inv_stocktake_line",
        uniqueConstraints = @jakarta.persistence.UniqueConstraint(
                columnNames = {"tenant_id", "stocktake_id", "inventory_id"}))
public class StocktakeLine extends BaseEntity {

    @Column(name = "stocktake_id", nullable = false)
    private Long stocktakeId;

    @Column(name = "inventory_id", nullable = false)
    private Long inventoryId;

    /** 账面数（盘点开始时点的 qty_total 快照） */
    @Column(name = "book_qty", nullable = false)
    private int bookQty;

    /** 实盘数（提交时填） */
    @Column(name = "counted_qty")
    private Integer countedQty;

    /** 差异 = 实盘 - 账面（提交时落） */
    @Column(name = "diff_qty")
    private Integer diffQty;

    public Long getStocktakeId() { return stocktakeId; }
    public void setStocktakeId(Long stocktakeId) { this.stocktakeId = stocktakeId; }
    public Long getInventoryId() { return inventoryId; }
    public void setInventoryId(Long inventoryId) { this.inventoryId = inventoryId; }
    public int getBookQty() { return bookQty; }
    public void setBookQty(int bookQty) { this.bookQty = bookQty; }
    public Integer getCountedQty() { return countedQty; }
    public void setCountedQty(Integer countedQty) { this.countedQty = countedQty; }
    public Integer getDiffQty() { return diffQty; }
    public void setDiffQty(Integer diffQty) { this.diffQty = diffQty; }
}
