package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 退件行：清点分正品/次品两数（次品数可编辑，TC-WP04-009）；处置分开推进。
 * 次品处置状态自 D0010 起<b>数据化</b>：defectiveDispositionCode 存处置状态代码
 * （DispositionState.code，如 REPAIR_RETURN / DISPOSE 或运营自定义态），不再写死枚举；
 * dispositionDocNo / dispositionDestination 为出仓类处置（返修/弃置）的单据与去向留痕
 * （异常必有落点）。销毁类处置走 DestructionAudit 审批流，执行后回填 DISPOSE 态代码。
 */
@Entity
@Table(name = "in_return_line")
public class ReturnLine extends BaseEntity {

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

    /** 次品处置状态代码（DispositionState.code；未处置为 null，D0010 数据化口径）。 */
    @Column(name = "defective_disposition_code", length = 32)
    private String defectiveDispositionCode;

    /** 出仓类处置的执行单据号（返修 = RPR 单号；留痕回查）。 */
    @Column(length = 32)
    private String dispositionDocNo;

    /** 出仓类处置的去向（返修商家地址/弃置去向；落点留痕）。 */
    @Column(length = 128)
    private String dispositionDestination;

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
    public String getDefectiveDispositionCode() { return defectiveDispositionCode; }
    public void setDefectiveDispositionCode(String v) { this.defectiveDispositionCode = v; }
    public String getDispositionDocNo() { return dispositionDocNo; }
    public void setDispositionDocNo(String v) { this.dispositionDocNo = v; }
    public String getDispositionDestination() { return dispositionDestination; }
    public void setDispositionDestination(String v) { this.dispositionDestination = v; }
}
