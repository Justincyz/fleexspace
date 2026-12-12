package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 通用费用记录（决策 D0003 / P0012 项三 c / 规格 §4.4 + §7.8）：
 * 头程（海运/空运）等未结构化费用的独立记账载体——记金额、币种、备注、
 * 关联单据（可空），先把账记上、能汇总能对账；不经报价方案计价、
 * 不生成计费事实，与费用单手动调整行不互相替代。
 * 账务衔接：归客户 × 币种，未出账时不扣款；随账单汇集出账时转已出账
 * 并按调整行同口径过账客户余额（BillService），账单废弃时回滚未出账
 * 并等额冲回，核销口径与费用单一致（规格 §5.7）。
 * 作废为终态、不物理删除（仿公告口径 P0010）；已出账记录不可作废，
 * 须先废弃所属账单回滚后再作废。金额行级四舍五入至 4 位（D0008）。
 */
@Entity
@Table(name = "bl_generic_fee_record",
        uniqueConstraints = @UniqueConstraint(name = "uq_bl_generic_fee_record_doc_no",
                columnNames = {"tenant_id", "doc_no"}))
public class GenericFeeRecord extends BaseEntity {

    /** 状态：未出账 → 已出账（账单汇集时点）；未出账 → 已作废（终态）。 */
    public enum Status { UNBILLED, BILLED, VOIDED }

    /** 关联单据类型（存在性与客户归属在服务层校验；关联可空，类型与单号须同有同无）。 */
    public enum RelatedDocType { INBOUND_ORDER, OUTBOUND_ORDER, RETURN_ORDER, FEE_DOCUMENT, BILL }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long customerId;

    /** 金额（可负 = 冲减类记账；零金额拒绝，服务层校验）。 */
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 8)
    private String currency;

    @Column(length = 512)
    private String remark;

    @Enumerated(EnumType.STRING)
    @Column(length = 24)
    private RelatedDocType relatedDocType;

    @Column(length = 64)
    private String relatedDocNo;

    /** 业务日期（费用所属日期；账单账期汇集口径与费用单 businessDate 一致，缺省记账当日）。 */
    @Column(nullable = false)
    private LocalDate businessDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.UNBILLED;

    /** 所属账单（账单汇集时回填；账单废弃时清空回滚）。 */
    @Column
    private Long billId;

    @Column(length = 64)
    private String voidedBy;

    @Column
    private Instant voidedAt;

    @Column(length = 512)
    private String voidReason;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal v) { this.amount = v; }
    public String getCurrency() { return currency; }
    public void setCurrency(String v) { this.currency = v; }
    public String getRemark() { return remark; }
    public void setRemark(String v) { this.remark = v; }
    public RelatedDocType getRelatedDocType() { return relatedDocType; }
    public void setRelatedDocType(RelatedDocType v) { this.relatedDocType = v; }
    public String getRelatedDocNo() { return relatedDocNo; }
    public void setRelatedDocNo(String v) { this.relatedDocNo = v; }
    public LocalDate getBusinessDate() { return businessDate; }
    public void setBusinessDate(LocalDate v) { this.businessDate = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public Long getBillId() { return billId; }
    public void setBillId(Long v) { this.billId = v; }
    public String getVoidedBy() { return voidedBy; }
    public void setVoidedBy(String v) { this.voidedBy = v; }
    public Instant getVoidedAt() { return voidedAt; }
    public void setVoidedAt(Instant v) { this.voidedAt = v; }
    public String getVoidReason() { return voidReason; }
    public void setVoidReason(String v) { this.voidReason = v; }
}
