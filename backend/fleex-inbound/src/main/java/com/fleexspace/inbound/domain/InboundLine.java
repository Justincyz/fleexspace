package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 入库单行：预报 / 实收 / 已上架三数量分开记。
 * 在途口径（规格 §6.1）：在途 = (预报 − 实收) 已预报未收货 + (实收 − 已上架) 已收货未上架（含部分上架剩余）。
 */
@Entity
@Table(name = "in_inbound_line")
public class InboundLine extends BaseEntity {

    @Column(nullable = false)
    private Long inboundOrderId;

    @Column(nullable = false)
    private Long productId;

    @Column(nullable = false)
    private int forecastQty;

    @Column(nullable = false)
    private int receivedQty;

    @Column(nullable = false)
    private int putawayQty;

    public Long getInboundOrderId() { return inboundOrderId; }
    public void setInboundOrderId(Long v) { this.inboundOrderId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public int getForecastQty() { return forecastQty; }
    public void setForecastQty(int v) { this.forecastQty = v; }
    public int getReceivedQty() { return receivedQty; }
    public void setReceivedQty(int v) { this.receivedQty = v; }
    public int getPutawayQty() { return putawayQty; }
    public void setPutawayQty(int v) { this.putawayQty = v; }
}
