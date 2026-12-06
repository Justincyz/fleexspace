package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;

/**
 * 箱型主数据（TC-WP02-008）：客户自定义箱型，箱条码在客户内唯一，
 * 可作箱库存单位（箱库存生成在 WP-04 联动）；被入库单引用后删除拦截（引用判定走 SPI）。
 */
@Entity
@Table(name = "md_box_type",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "customer_id", "barcode"}))
public class BoxType extends BaseEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    /** 箱条码（自定义箱条码，客户内唯一） */
    @Column(nullable = false, length = 64)
    private String barcode;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(name = "length_cm", precision = 10, scale = 2)
    private BigDecimal lengthCm;

    @Column(name = "width_cm", precision = 10, scale = 2)
    private BigDecimal widthCm;

    @Column(name = "height_cm", precision = 10, scale = 2)
    private BigDecimal heightCm;

    @Column(name = "weight_kg", precision = 10, scale = 3)
    private BigDecimal weightKg;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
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
}
