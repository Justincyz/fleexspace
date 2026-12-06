package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 转运箱（行内逐箱）：收货入口按箱保留——未收箱在整单出库后仍可继续收货（TC-WP05-013 的落点），
 * 因为整单在未收齐时根本不允许出库关单。boxWeightKg 为拣货费分档基数（TC-WP05-012）。
 */
@Entity
@Table(name = "out_transshipment_box")
public class TransshipmentBox extends BaseEntity {

    @Column(nullable = false)
    private Long transshipmentLineId;

    @Column(nullable = false)
    private int boxNo;

    @Column(precision = 12, scale = 3)
    private BigDecimal boxWeightKg;

    @Column(nullable = false)
    private boolean received;

    @Column(nullable = false)
    private boolean shipped;

    public Long getTransshipmentLineId() { return transshipmentLineId; }
    public void setTransshipmentLineId(Long v) { this.transshipmentLineId = v; }
    public int getBoxNo() { return boxNo; }
    public void setBoxNo(int v) { this.boxNo = v; }
    public BigDecimal getBoxWeightKg() { return boxWeightKg; }
    public void setBoxWeightKg(BigDecimal v) { this.boxWeightKg = v; }
    public boolean isReceived() { return received; }
    public void setReceived(boolean v) { this.received = v; }
    public boolean isShipped() { return shipped; }
    public void setShipped(boolean v) { this.shipped = v; }
}
