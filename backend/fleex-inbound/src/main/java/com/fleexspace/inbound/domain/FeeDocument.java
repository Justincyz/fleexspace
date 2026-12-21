package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 费用单（WP-04 只落生成时点与单据结构；金额计算引擎属 WP-07）。
 * 生成时点：入库=上架全部完成（TC-WP04-003/008）、退件=处理完成。
 * supplementary=true 为补收等补充单，与主单分开（TC-WP04-001）；sourceRef 区分同源多单（如补收上架单号）。
 * 金额口径：入库占位费率见 PlaceholderInboundFeeCalculator；退件严格按方案计费项注册表，无项即 0 元空单。
 */
@Entity
// 深挖四轮：生成幂等键 DB 兜底——同租户同来源类型/来源单/来源引用至多一单
// （服务层先查后插并发下可双单双扣，迁移第三十七支草案同名唯一索引）。
@Table(name = "in_fee_document", uniqueConstraints = @UniqueConstraint(
        name = "uq_in_fee_document_source_key",
        columnNames = {"tenant_id", "source_type", "source_id", "source_ref"}))
public class FeeDocument extends BaseEntity {

    public enum SourceType { INBOUND, RETURN, OUTBOUND, RENT, DEFECTIVE_DISPOSAL, EXCEPTION_PARCEL }

    /**
     * 费用单状态（规格 §5.7）：未计费（无方案/未计价）→ 已计费（已按方案计价并过账余额）
     * → 已出账（被账单汇集生成时点转入，批次 C/M1 口径：费用单在账单「生成」时即已出账）。
     * 账单废弃时费用单由已出账回滚为已计费（批次 M1）。
     */
    public enum Status { UNBILLED, BILLED, POSTED }

    /** 成本侧计费状态（规格 §7.1 双面口径）：无生效应付方案时成本恒为未计费，利润不得展示为真（TC 批次 M3）。 */
    public enum CostStatus { NOT_CALCULATED, CALCULATED }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private SourceType sourceType;

    @Column(nullable = false)
    private Long sourceId;

    @Column(length = 32)
    private String sourceDocNo;

    @Column(length = 32)
    private String sourceRef;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal totalAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.UNBILLED;

    @Column(nullable = false)
    private boolean supplementary;

    /** 定价所用应收总报价方案（WP-07 方案驱动计算落痕；无方案计费时为空，金额 0）。 */
    @Column
    private Long planId;

    /** 业务日期（计费所属日期：入库=上架完成日、出库=出库完成日、仓租=归属日；方案按此日期落生效期取价）。 */
    @Column
    private java.time.LocalDate businessDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CostStatus costStatus = CostStatus.NOT_CALCULATED;

    /** 成本合计（应付侧，costStatus=CALCULATED 时有值；成本行以 FeeDocumentLine.side=COST 落在同一单据）。 */
    @Column(precision = 19, scale = 4)
    private BigDecimal costTotalAmount;

    /** 成本口径标注：未计成本时必须明示原因（如「未计成本：无生效应付方案」），禁止伪利润（规格 §7.1）。 */
    @Column(length = 255)
    private String costNote;

    /** 计费币种（WP-09：由定价方案币种落痕；无方案未计费时为空）。余额过账与账单汇集均按此币种。 */
    @Column(length = 8)
    private String currency;

    /** 所属账单（WP-09：账单生成汇集时回填；账单废弃时清空回滚）。 */
    @Column
    private Long billId;

    /**
     * 结算金额（WP-09，TC-WP09-012 口径）：实际过账客户余额的金额。
     * 现行计费引擎在行级即四舍五入至 4 位（运费/操作费计算器均在行级 setScale(4)），
     * 故结算金额与显示合计（totalAmount = 行金额之和）在本系统内恒等——领星实测的
     * 「显示 47.6140 / 实扣 47.6138」0.0002 差源于其行级未舍入入账，本系统以行级
     * 舍入后入账从结构上消除该差，口径在此明示，不得误判为账目错误。
     */
    @Column(precision = 19, scale = 4)
    private BigDecimal settlementAmount;

    /** 是否做过手动调整（WP-09）：调整落痕后本单不可重新计费（批次 C 口径，规格 §5.7）。 */
    @Column(nullable = false)
    private boolean adjusted;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @JoinColumn(name = "fee_document_id")
    private List<FeeDocumentLine> lines = new ArrayList<>();

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public SourceType getSourceType() { return sourceType; }
    public void setSourceType(SourceType v) { this.sourceType = v; }
    public Long getSourceId() { return sourceId; }
    public void setSourceId(Long v) { this.sourceId = v; }
    public String getSourceDocNo() { return sourceDocNo; }
    public void setSourceDocNo(String v) { this.sourceDocNo = v; }
    public String getSourceRef() { return sourceRef; }
    public void setSourceRef(String v) { this.sourceRef = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal v) { this.totalAmount = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public boolean isSupplementary() { return supplementary; }
    public void setSupplementary(boolean v) { this.supplementary = v; }
    public Long getPlanId() { return planId; }
    public void setPlanId(Long v) { this.planId = v; }
    public java.time.LocalDate getBusinessDate() { return businessDate; }
    public void setBusinessDate(java.time.LocalDate v) { this.businessDate = v; }
    public CostStatus getCostStatus() { return costStatus; }
    public void setCostStatus(CostStatus v) { this.costStatus = v; }
    public BigDecimal getCostTotalAmount() { return costTotalAmount; }
    public void setCostTotalAmount(BigDecimal v) { this.costTotalAmount = v; }
    public String getCostNote() { return costNote; }
    public void setCostNote(String v) { this.costNote = v; }
    public String getCurrency() { return currency; }
    public void setCurrency(String v) { this.currency = v; }
    public Long getBillId() { return billId; }
    public void setBillId(Long v) { this.billId = v; }
    public BigDecimal getSettlementAmount() { return settlementAmount; }
    public void setSettlementAmount(BigDecimal v) { this.settlementAmount = v; }
    public boolean isAdjusted() { return adjusted; }
    public void setAdjusted(boolean v) { this.adjusted = v; }
    public List<FeeDocumentLine> getLines() { return lines; }
    public void setLines(List<FeeDocumentLine> v) { this.lines = v; }
}
