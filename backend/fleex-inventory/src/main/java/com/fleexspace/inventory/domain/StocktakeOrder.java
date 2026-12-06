package com.fleexspace.inventory.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 盘点单（规格 §4.3 / §5.8）：范围 = 按产品或按库位。
 * 复刻正置口径（领星实测关系反置，缺陷 #17）：
 * 有锁定库存也允许开始盘点（盘的是账面与实物差异）；盘点进行中范围内库存行被冻结
 * （Inventory.stocktakeId 指向本单），冻结行不进锁定候选、不得出库扣减；提交后差异即时落账并解冻。
 */
@Entity
@Table(name = "inv_stocktake_order")
public class StocktakeOrder extends BaseEntity {

    public enum ScopeType {
        /** 按产品（该仓该客户该产品全部行） */
        PRODUCT,
        /** 按库位（该库位全部行） */
        LOCATION
    }

    public enum Status {
        IN_PROGRESS,
        COMPLETED,
        CANCELLED
    }

    @Enumerated(EnumType.STRING)
    @Column(name = "scope_type", nullable = false, length = 16)
    private ScopeType scopeType;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Column(name = "product_id")
    private Long productId;

    @Column(name = "location_id")
    private Long locationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.IN_PROGRESS;

    public ScopeType getScopeType() { return scopeType; }
    public void setScopeType(ScopeType scopeType) { this.scopeType = scopeType; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long warehouseId) { this.warehouseId = warehouseId; }
    public Long getProductId() { return productId; }
    public void setProductId(Long productId) { this.productId = productId; }
    public Long getLocationId() { return locationId; }
    public void setLocationId(Long locationId) { this.locationId = locationId; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
}
