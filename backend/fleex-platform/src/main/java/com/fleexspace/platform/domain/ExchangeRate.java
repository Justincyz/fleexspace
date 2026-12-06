package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;

/**
 * 汇率（规格 §3.1 系统设置 / TC-WP01-014）：OMP 自维护多币种汇率，
 * 更新时间留痕由 BaseEntity.updatedAt + 审计日志双锚（规格 §2.3：汇率在 OMP 自维护）。
 */
@Entity
@Table(name = "platform_exchange_rate",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "from_currency", "to_currency"}))
public class ExchangeRate extends BaseEntity {

    @Column(name = "from_currency", nullable = false, length = 8)
    private String fromCurrency;

    @Column(name = "to_currency", nullable = false, length = 8)
    private String toCurrency;

    @Column(nullable = false, precision = 19, scale = 8)
    private BigDecimal rate;

    public String getFromCurrency() { return fromCurrency; }
    public void setFromCurrency(String fromCurrency) { this.fromCurrency = fromCurrency; }
    public String getToCurrency() { return toCurrency; }
    public void setToCurrency(String toCurrency) { this.toCurrency = toCurrency; }
    public BigDecimal getRate() { return rate; }
    public void setRate(BigDecimal rate) { this.rate = rate; }
}
