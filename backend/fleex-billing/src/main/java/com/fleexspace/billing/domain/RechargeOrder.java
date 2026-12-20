package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 充值单（规格 §5.7 / 批次 M 实测链，TC-WP09-007，WP-09）：OMS 提交（线下登记，凭证附件 +
 * OCR 回填字段）→ OMP 审核 → 通过入账 / 驳回不入账（无回滚动作，驳回即终态待客户重提）。
 * 币种必选（未选拦截）；OCR 回填的金额/流水号在提交后、审核前可人工修正（实测 OCR 误读须可改）。
 */
@Entity
@Table(name = "bl_recharge_order")
public class RechargeOrder extends BaseEntity {

    public enum Status { PENDING, APPROVED, REJECTED }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false, length = 8)
    private String currency;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    /** 银行流水号（OCR 回填或人工录入，审核前可修正）。 */
    @Column(length = 64)
    private String serialNo;

    /** 凭证附件引用（上传凭证文件标识）。 */
    @Column(length = 128)
    private String voucherRef;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Status status = Status.PENDING;

    /**
     * 客户端幂等键（深挖三轮，契约 OMS v1.0.36）：OMS 提交时经 Idempotency-Key
     * 头携带，同租户同客户同键唯一（迁移第三十六支部分唯一索引兜底）；未携带
     * 为 null（多次提交各落一单，原口径）。不回显客户端。
     */
    @JsonIgnore
    @Column(length = 128)
    private String idempotencyKey;

    @Column(length = 64)
    private String auditedBy;

    @Column(length = 255)
    private String auditNote;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public String getCurrency() { return currency; }
    public void setCurrency(String v) { this.currency = v; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal v) { this.amount = v; }
    public String getSerialNo() { return serialNo; }
    public void setSerialNo(String v) { this.serialNo = v; }
    public String getVoucherRef() { return voucherRef; }
    public void setVoucherRef(String v) { this.voucherRef = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String v) { this.idempotencyKey = v; }
    public String getAuditedBy() { return auditedBy; }
    public void setAuditedBy(String v) { this.auditedBy = v; }
    public String getAuditNote() { return auditNote; }
    public void setAuditNote(String v) { this.auditNote = v; }
}
