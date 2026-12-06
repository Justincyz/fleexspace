package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/** 费用单行：费用项 × 数量 × 单价 = 金额（金额 4 位小数，与领星费用单展示口径一致）。 */
@Entity
@Table(name = "in_fee_document_line")
public class FeeDocumentLine extends BaseEntity {

    /** 双面口径（规格 §7.1）：RECEIVABLE = 费用详情（应收）、COST = 成本详情（应付）。 */
    public enum Side { RECEIVABLE, COST }

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Side side = Side.RECEIVABLE;

    /** 定价所用费用项 ID（WP-07 方案驱动行；手工/占位行可为空）。 */
    @Column
    private Long feeItemId;

    @Column(length = 64)
    private String feeItemName;

    @Column(nullable = false)
    private int qty;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal unitPrice = BigDecimal.ZERO;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount = BigDecimal.ZERO;

    /** 计算留痕（规格 §7.4/§7.5：命中规则、代入参数、计费重与裁决过程，逐票可重演）。 */
    @Column(length = 2048)
    private String calcTrace;

    /**
     * 手动调整行标记（WP-09）：费用单手动调整新增的行（增值服务勾选计费 / 人工增减行）为 true；
     * 调整行金额不在计费时点过账余额，而在费用单出账（账单生成）时合并过账（批次 I 口径，TC-WP09-008）。
     */
    @Column(nullable = false)
    private boolean adjustment;

    public Side getSide() { return side; }
    public void setSide(Side v) { this.side = v; }
    public Long getFeeItemId() { return feeItemId; }
    public void setFeeItemId(Long v) { this.feeItemId = v; }
    public String getCalcTrace() { return calcTrace; }
    public void setCalcTrace(String v) { this.calcTrace = v; }
    public String getFeeItemName() { return feeItemName; }
    public void setFeeItemName(String v) { this.feeItemName = v; }
    public int getQty() { return qty; }
    public void setQty(int v) { this.qty = v; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal v) { this.unitPrice = v; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal v) { this.amount = v; }
    public boolean isAdjustment() { return adjustment; }
    public void setAdjustment(boolean v) { this.adjustment = v; }
}
