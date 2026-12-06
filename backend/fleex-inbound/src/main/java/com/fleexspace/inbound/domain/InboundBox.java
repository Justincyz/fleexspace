package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 入库箱（分箱收货）：一箱一行，每箱生成一张独立上架单（TC-WP04-005）。
 * boxMarkNo 为箱唛（到仓扫描可命中）；asBox=true 时整箱以箱库存形态上架（TC-WP04-016）。
 */
@Entity
@Table(name = "in_inbound_box")
public class InboundBox extends BaseEntity {

    @Column(nullable = false)
    private Long inboundOrderId;

    @Column(nullable = false, length = 64)
    private String boxMarkNo;

    /** 客户箱条码（箱库存的识别码；散件收货时与箱唛同值）。 */
    @Column(length = 64)
    private String boxBarcode;

    @Column(nullable = false)
    private Long productId;

    /** 箱内件数。 */
    @Column(nullable = false)
    private int qty;

    @Column(nullable = false)
    private boolean asBox;

    @Column
    private Long putawayOrderId;

    public Long getInboundOrderId() { return inboundOrderId; }
    public void setInboundOrderId(Long v) { this.inboundOrderId = v; }
    public String getBoxMarkNo() { return boxMarkNo; }
    public void setBoxMarkNo(String v) { this.boxMarkNo = v; }
    public String getBoxBarcode() { return boxBarcode; }
    public void setBoxBarcode(String v) { this.boxBarcode = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public int getQty() { return qty; }
    public void setQty(int v) { this.qty = v; }
    public boolean isAsBox() { return asBox; }
    public void setAsBox(boolean v) { this.asBox = v; }
    public Long getPutawayOrderId() { return putawayOrderId; }
    public void setPutawayOrderId(Long v) { this.putawayOrderId = v; }
}
