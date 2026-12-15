package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 平台 SKU 映射（规格 §11.1.6.1 SKU 配对）：平台 SKU ↔ 系统产品，
 * 并持久化平台侧不可变标识（商品/变体/库存项 ID），库存回写以
 * 不可变 ID 为准、卖家 SKU 只作 join key（规格 §11.1.6.3）。
 * 订单摄入时同步 upsert int_pairing（订单池 SKU 解析同源），
 * 未映射 SKU 不自动履约——走订单池未知 SKU 建档待审核挂起。
 */
@Entity
@Table(name = "int_platform_sku_mapping",
        uniqueConstraints = @UniqueConstraint(name = "uq_int_platform_sku",
                columnNames = {"tenant_id", "platform_connection_id", "platform_sku"}))
public class PlatformSkuMapping extends BaseEntity {

    public enum Status { ACTIVE, PENDING_REVIEW, DISABLED }

    @Column(name = "platform_connection_id", nullable = false)
    private Long platformConnectionId;

    @Column(name = "platform_sku", nullable = false, length = 128)
    private String platformSku;

    @Column(name = "platform_product_id", length = 256)
    private String platformProductId;

    @Column(name = "platform_variant_id", length = 256)
    private String platformVariantId;

    @Column(name = "platform_inventory_item_id", length = 256)
    private String platformInventoryItemId;

    @Column(name = "product_id")
    private Long productId;

    @Column(name = "system_sku", length = 128)
    private String systemSku;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status = Status.ACTIVE;

    public Long getPlatformConnectionId() { return platformConnectionId; }
    public void setPlatformConnectionId(Long v) { this.platformConnectionId = v; }
    public String getPlatformSku() { return platformSku; }
    public void setPlatformSku(String v) { this.platformSku = v; }
    public String getPlatformProductId() { return platformProductId; }
    public void setPlatformProductId(String v) { this.platformProductId = v; }
    public String getPlatformVariantId() { return platformVariantId; }
    public void setPlatformVariantId(String v) { this.platformVariantId = v; }
    public String getPlatformInventoryItemId() { return platformInventoryItemId; }
    public void setPlatformInventoryItemId(String v) { this.platformInventoryItemId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public String getSystemSku() { return systemSku; }
    public void setSystemSku(String v) { this.systemSku = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
