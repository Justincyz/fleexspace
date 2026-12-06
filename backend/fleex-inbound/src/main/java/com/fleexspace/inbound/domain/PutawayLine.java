package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 上架单行：计划 = 实收数量（部分上架按行推进，TC-WP04-003）。
 * asBox=true 时完成动作落箱库存而非产品库存，qtyPerBox 为每箱件数，完成量必须按整箱推进。
 */
@Entity
@Table(name = "in_putaway_line")
public class PutawayLine extends BaseEntity {

    @Column(nullable = false)
    private Long putawayOrderId;

    @Column(nullable = false)
    private Long productId;

    @Column(nullable = false)
    private int plannedQty;

    @Column(nullable = false)
    private int doneQty;

    /** 最近一次上架落点库位。 */
    @Column
    private Long locationId;

    @Column(nullable = false)
    private boolean asBox;

    @Column
    private Integer qtyPerBox;

    @Column(length = 64)
    private String boxBarcode;

    public Long getPutawayOrderId() { return putawayOrderId; }
    public void setPutawayOrderId(Long v) { this.putawayOrderId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public int getPlannedQty() { return plannedQty; }
    public void setPlannedQty(int v) { this.plannedQty = v; }
    public int getDoneQty() { return doneQty; }
    public void setDoneQty(int v) { this.doneQty = v; }
    public Long getLocationId() { return locationId; }
    public void setLocationId(Long v) { this.locationId = v; }
    public boolean isAsBox() { return asBox; }
    public void setAsBox(boolean v) { this.asBox = v; }
    public Integer getQtyPerBox() { return qtyPerBox; }
    public void setQtyPerBox(Integer v) { this.qtyPerBox = v; }
    public String getBoxBarcode() { return boxBarcode; }
    public void setBoxBarcode(String v) { this.boxBarcode = v; }
}
