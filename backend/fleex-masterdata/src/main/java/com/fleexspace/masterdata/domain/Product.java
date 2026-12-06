package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;

/**
 * 产品（规格 §4.2）：客户所有；SKU 在客户内唯一。
 * status：待审核 / 已审核（免审客户创建即已审核）。
 * measured* 为 WMS 新品维护实测尺寸重量字段位（§2.3：以实测值为准；首入仓未维护时 isNewPending=true，收货阻塞在 WP-04）。
 */
@Entity
@Table(name = "md_product",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "customer_id", "sku"}))
public class Product extends BaseEntity {

    public enum Status {
        /** 待审核 */
        PENDING_REVIEW,
        /** 已审核 */
        APPROVED
    }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(nullable = false, length = 64)
    private String sku;

    @Column(length = 64)
    private String barcode;

    @Column(nullable = false, length = 256)
    private String name;

    @Column(name = "length_cm", precision = 10, scale = 2)
    private BigDecimal lengthCm;

    @Column(name = "width_cm", precision = 10, scale = 2)
    private BigDecimal widthCm;

    @Column(name = "height_cm", precision = 10, scale = 2)
    private BigDecimal heightCm;

    @Column(name = "weight_kg", precision = 10, scale = 3)
    private BigDecimal weightKg;

    /** WMS 实测值（新品维护后回填） */
    @Column(name = "measured_length_cm", precision = 10, scale = 2)
    private BigDecimal measuredLengthCm;

    @Column(name = "measured_width_cm", precision = 10, scale = 2)
    private BigDecimal measuredWidthCm;

    @Column(name = "measured_height_cm", precision = 10, scale = 2)
    private BigDecimal measuredHeightCm;

    @Column(name = "measured_weight_kg", precision = 10, scale = 3)
    private BigDecimal measuredWeightKg;

    @Column(name = "declared_price", precision = 19, scale = 4)
    private BigDecimal declaredPrice;

    @Column(length = 64)
    private String origin;

    /** 货物类型（普货等） */
    @Column(length = 32)
    private String type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING_REVIEW;

    /** 待新品维护：首入仓产品未确认实测尺寸重量前为 true */
    @Column(name = "is_new_pending", nullable = false)
    private boolean newPending = true;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getSku() { return sku; }
    public void setSku(String sku) { this.sku = sku; }
    public String getBarcode() { return barcode; }
    public void setBarcode(String barcode) { this.barcode = barcode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public BigDecimal getLengthCm() { return lengthCm; }
    public void setLengthCm(BigDecimal v) { this.lengthCm = v; }
    public BigDecimal getWidthCm() { return widthCm; }
    public void setWidthCm(BigDecimal v) { this.widthCm = v; }
    public BigDecimal getHeightCm() { return heightCm; }
    public void setHeightCm(BigDecimal v) { this.heightCm = v; }
    public BigDecimal getWeightKg() { return weightKg; }
    public void setWeightKg(BigDecimal v) { this.weightKg = v; }
    public BigDecimal getMeasuredLengthCm() { return measuredLengthCm; }
    public void setMeasuredLengthCm(BigDecimal v) { this.measuredLengthCm = v; }
    public BigDecimal getMeasuredWidthCm() { return measuredWidthCm; }
    public void setMeasuredWidthCm(BigDecimal v) { this.measuredWidthCm = v; }
    public BigDecimal getMeasuredHeightCm() { return measuredHeightCm; }
    public void setMeasuredHeightCm(BigDecimal v) { this.measuredHeightCm = v; }
    public BigDecimal getMeasuredWeightKg() { return measuredWeightKg; }
    public void setMeasuredWeightKg(BigDecimal v) { this.measuredWeightKg = v; }
    public BigDecimal getDeclaredPrice() { return declaredPrice; }
    public void setDeclaredPrice(BigDecimal v) { this.declaredPrice = v; }
    public String getOrigin() { return origin; }
    public void setOrigin(String origin) { this.origin = origin; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public boolean isNewPending() { return newPending; }
    public void setNewPending(boolean newPending) { this.newPending = newPending; }
}
