package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 波次拣货行（TC-WP05-004）：两种视图同源生成——
 * SUMMARY 汇总拣货：同波次同 SKU 同库位合并一行（多单同 SKU 合并）；
 * PER_ORDER 分拣拣货：按出库单逐单成行。两种拣货单都从本表打印/展示。
 * 库位来自锁定分配（inv_inventory_lock），拣货任务与实际锁定一一对应。
 */
@Entity
@Table(name = "out_wave_pick_line")
public class WavePickLine extends BaseEntity {

    public enum ViewType { SUMMARY, PER_ORDER }

    @Column(nullable = false)
    private Long waveId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private ViewType viewType;

    /** SUMMARY 行为空；PER_ORDER 行指向出库单。 */
    private Long outboundOrderId;

    @Column(nullable = false)
    private Long productId;

    @Column(nullable = false, length = 64)
    private String sku;

    @Column(nullable = false)
    private Long locationId;

    @Column(nullable = false)
    private int qty;

    public Long getWaveId() { return waveId; }
    public void setWaveId(Long v) { this.waveId = v; }
    public ViewType getViewType() { return viewType; }
    public void setViewType(ViewType v) { this.viewType = v; }
    public Long getOutboundOrderId() { return outboundOrderId; }
    public void setOutboundOrderId(Long v) { this.outboundOrderId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public String getSku() { return sku; }
    public void setSku(String v) { this.sku = v; }
    public Long getLocationId() { return locationId; }
    public void setLocationId(Long v) { this.locationId = v; }
    public int getQty() { return qty; }
    public void setQty(int v) { this.qty = v; }
}
