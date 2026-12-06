package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 退件行：清点分正品/次品两数（次品数可编辑，TC-WP04-009）；处置分开推进——
 * 正品上架正品区、次品上架次品区或销毁（销毁走 DestructionAudit 审批流，不经本行的直接处置）。
 */
@Entity
@Table(name = "in_return_line")
public class ReturnLine extends BaseEntity {

    public enum DefectiveDisposition { NONE, PUTAWAY_DEFECTIVE, DESTROY }

    @Column(nullable = false)
    private Long returnOrderId;

    @Column(nullable = false)
    private Long productId;

    @Column(nullable = false)
    private int forecastQty;

    @Column(nullable = false)
    private int countedGoodQty;

    @Column(nullable = false)
    private int countedDefectiveQty;

    @Column(nullable = false)
    private boolean goodProcessed;

    @Column(nullable = false)
    private boolean defectiveProcessed;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DefectiveDisposition defectiveDisposition = DefectiveDisposition.NONE;

    public Long getReturnOrderId() { return returnOrderId; }
    public void setReturnOrderId(Long v) { this.returnOrderId = v; }
    public Long getProductId() { return productId; }
    public void setProductId(Long v) { this.productId = v; }
    public int getForecastQty() { return forecastQty; }
    public void setForecastQty(int v) { this.forecastQty = v; }
    public int getCountedGoodQty() { return countedGoodQty; }
    public void setCountedGoodQty(int v) { this.countedGoodQty = v; }
    public int getCountedDefectiveQty() { return countedDefectiveQty; }
    public void setCountedDefectiveQty(int v) { this.countedDefectiveQty = v; }
    public boolean isGoodProcessed() { return goodProcessed; }
    public void setGoodProcessed(boolean v) { this.goodProcessed = v; }
    public boolean isDefectiveProcessed() { return defectiveProcessed; }
    public void setDefectiveProcessed(boolean v) { this.defectiveProcessed = v; }
    public DefectiveDisposition getDefectiveDisposition() { return defectiveDisposition; }
    public void setDefectiveDisposition(DefectiveDisposition v) { this.defectiveDisposition = v; }
}
