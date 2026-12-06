package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.LocalDate;

/**
 * 箱库存（批次 J8 修正口径：领星标准流程不可达，复刻做成可达路径）：
 * 以「箱」为库存单位记账（箱数 × 每箱件数），与产品库存账本分开；
 * 拆箱转产品（convertToProducts）时按整箱件数入产品库存（TC-WP04-016）。
 */
@Entity
@Table(name = "in_box_inventory")
public class BoxInventory extends BaseEntity {

    public enum Status { IN_STOCK, DEPLETED }

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    @Column(nullable = false)
    private Long productId;

    @Column(nullable = false)
    private Long locationId;

    /** 批次号 = 上架日期（与产品库存同口径）。 */
    @Column(nullable = false)
    private LocalDate batchNo;

    @Column(nullable = false, length = 64)
    private String boxBarcode;

    @Column(nullable = false)
    private int qtyBoxes;

    @Column(nullable = false)
    private int qtyPerBox;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.IN_STOCK;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public Long getLocationId() { return locationId; }
    public void setLocationId(Long v) { this.locationId = v; }
    public LocalDate getBatchNo() { return batchNo; }
    public void setBatchNo(LocalDate v) { this.batchNo = v; }
    public String getBoxBarcode() { return boxBarcode; }
    public void setBoxBarcode(String v) { this.boxBarcode = v; }
    public int getQtyBoxes() { return qtyBoxes; }
    public void setQtyBoxes(int v) { this.qtyBoxes = v; }
    public int getQtyPerBox() { return qtyPerBox; }
    public void setQtyPerBox(int v) { this.qtyPerBox = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
