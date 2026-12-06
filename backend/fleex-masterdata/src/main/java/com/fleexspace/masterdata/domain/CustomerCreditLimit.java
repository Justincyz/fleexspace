package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 客户授信额度行（规格 §4.1 补丁 P0004 / 决策 D0006 ②：授信按「客户 × 币种」建模）。
 * 一客户可有多行、每币种至多一行，与 Customer.balance{}（多币种余额）同口径对齐：
 * 可下单金额（币种 C）= balance{C} + 本行 limit；无该币种行时授信按 0 计。
 * 到期清零逐行执行：一行到期仅清该行（limit → 0 且清空到期日），其余币种行不受影响（规格 §5.7）。
 * Customer 上的标量 credit_limit / credit_expiry 为一期遗留字段，仅作无授信行客户的兼容回落，
 * 新数据一律走本表（见 OrderableAmountService 与 WP-07 CustomerCreditService）。
 */
@Entity
@Table(name = "md_customer_credit_limit",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "customer_id", "currency"}))
public class CustomerCreditLimit extends BaseEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(nullable = false, length = 8)
    private String currency;

    @Column(name = "limit_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal limitAmount = BigDecimal.ZERO;

    /** 到期日（可空 = 长期有效）；到期后该行额度清零并清空本字段（逐行，见类注释）。 */
    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public String getCurrency() { return currency; }
    public void setCurrency(String v) { this.currency = v; }
    public BigDecimal getLimitAmount() { return limitAmount; }
    public void setLimitAmount(BigDecimal v) { this.limitAmount = v; }
    public LocalDate getExpiryDate() { return expiryDate; }
    public void setExpiryDate(LocalDate v) { this.expiryDate = v; }

    /** 截至某日是否已到期（到期日当天 24 点清零：到期日 < 今日即已清零，见 TC-WP07-024）。 */
    public boolean expiredAsOf(LocalDate date) {
        return expiryDate != null && expiryDate.isBefore(date);
    }
}
