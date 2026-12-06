package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 回库上架单明细行：逐锁定行记录回库数量与目标库位（原锁定所在库位），
 * 明细必须完整——领星「回库上架明细恒空」是批次 B 实锤缺陷，复刻以本表为完整性凭据。
 */
@Entity
@Table(name = "out_return_to_stock_line")
public class ReturnToStockLine extends BaseEntity {

    @Column(nullable = false)
    private Long returnOrderId;

    @Column(nullable = false)
    private Long productId;

    @Column(nullable = false, length = 64)
    private String sku;

    @Column(nullable = false)
    private int qty;

    /** 回库目标库位（= 该行锁定所在的库存库位）。 */
    @Column(nullable = false)
    private Long locationId;

    /** 回库的库存账本行。 */
    @Column(nullable = false)
    private Long inventoryId;

    public Long getReturnOrderId() { return returnOrderId; }
    public void setReturnOrderId(Long v) { this.returnOrderId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public String getSku() { return sku; }
    public void setSku(String v) { this.sku = v; }
    public int getQty() { return qty; }
    public void setQty(int v) { this.qty = v; }
    public Long getLocationId() { return locationId; }
    public void setLocationId(Long v) { this.locationId = v; }
    public Long getInventoryId() { return inventoryId; }
    public void setInventoryId(Long v) { this.inventoryId = v; }
}
