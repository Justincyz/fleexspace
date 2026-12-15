package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 预报池明细行（盘点 A2，与订单池明细同形）：外部 SKU → 系统产品解析结果 + 申报主数据快照。
 * 申报值/实测值双轨（§3.7）：本行存 ERP 申报尺寸重量，计费取产品实测值，
 * 申报值留痕可比对，不被来源系统改写计费依据。
 */
@Entity
@Table(name = "int_forecast_pool_line")
public class ForecastPoolLine extends BaseEntity {

    public enum SkuStatus {
        /** 配对命中或系统 SKU 直达且已审核 */
        KNOWN,
        /** 未知 SKU 已自动建档待审核（定案②，整单挂起） */
        AUTO_CREATED_PENDING_REVIEW,
        /** 已知但待审核/已驳回/已废弃，不可放行 */
        NOT_ORDERABLE
    }

    @Column(name = "forecast_pool_entry_id", nullable = false)
    private Long forecastPoolEntryId;

    @Column(name = "external_sku", nullable = false, length = 128)
    private String externalSku;

    @Column(name = "product_id")
    private Long productId;

    @Column(name = "system_sku", length = 64)
    private String systemSku;

    @Column(nullable = false)
    private int qty;

    @Enumerated(EnumType.STRING)
    @Column(name = "sku_status", nullable = false, length = 32)
    private SkuStatus skuStatus = SkuStatus.KNOWN;

    // ERP 申报主数据快照（双轨之申报轨）
    @Column(name = "declared_name", length = 256)
    private String declaredName;
    @Column(name = "declared_length_cm", precision = 10, scale = 2)
    private BigDecimal declaredLengthCm;
    @Column(name = "declared_width_cm", precision = 10, scale = 2)
    private BigDecimal declaredWidthCm;
    @Column(name = "declared_height_cm", precision = 10, scale = 2)
    private BigDecimal declaredHeightCm;
    @Column(name = "declared_weight_kg", precision = 10, scale = 3)
    private BigDecimal declaredWeightKg;
    @Column(name = "declared_unit_price", precision = 19, scale = 4)
    private BigDecimal declaredUnitPrice;

    public Long getForecastPoolEntryId() { return forecastPoolEntryId; }
    public void setForecastPoolEntryId(Long v) { this.forecastPoolEntryId = v; }
    public String getExternalSku() { return externalSku; }
    public void setExternalSku(String v) { this.externalSku = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public String getSystemSku() { return systemSku; }
    public void setSystemSku(String v) { this.systemSku = v; }
    public int getQty() { return qty; }
    public void setQty(int v) { this.qty = v; }
    public SkuStatus getSkuStatus() { return skuStatus; }
    public void setSkuStatus(SkuStatus v) { this.skuStatus = v; }
    public String getDeclaredName() { return declaredName; }
    public void setDeclaredName(String v) { this.declaredName = v; }
    public BigDecimal getDeclaredLengthCm() { return declaredLengthCm; }
    public void setDeclaredLengthCm(BigDecimal v) { this.declaredLengthCm = v; }
    public BigDecimal getDeclaredWidthCm() { return declaredWidthCm; }
    public void setDeclaredWidthCm(BigDecimal v) { this.declaredWidthCm = v; }
    public BigDecimal getDeclaredHeightCm() { return declaredHeightCm; }
    public void setDeclaredHeightCm(BigDecimal v) { this.declaredHeightCm = v; }
    public BigDecimal getDeclaredWeightKg() { return declaredWeightKg; }
    public void setDeclaredWeightKg(BigDecimal v) { this.declaredWeightKg = v; }
    public BigDecimal getDeclaredUnitPrice() { return declaredUnitPrice; }
    public void setDeclaredUnitPrice(BigDecimal v) { this.declaredUnitPrice = v; }
}
