package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 外挂费率周期行（只追加、不可变，见 FuelRateTable）。 */
@Entity
@Table(name = "bl_fuel_rate_row")
public class FuelRateRow extends BaseEntity {

    @Column(name = "table_id", nullable = false)
    private Long tableId;

    @Column(name = "period_from", nullable = false)
    private LocalDate periodFrom;

    @Column(name = "period_to", nullable = false)
    private LocalDate periodTo;

    /** 费率值（百分数，如 36.25 表示 36.25%）。 */
    @Column(name = "rate_pct", nullable = false, precision = 19, scale = 6)
    private BigDecimal ratePct;

    public Long getTableId() { return tableId; }
    public void setTableId(Long v) { this.tableId = v; }
    public LocalDate getPeriodFrom() { return periodFrom; }
    public void setPeriodFrom(LocalDate v) { this.periodFrom = v; }
    public LocalDate getPeriodTo() { return periodTo; }
    public void setPeriodTo(LocalDate v) { this.periodTo = v; }
    public BigDecimal getRatePct() { return ratePct; }
    public void setRatePct(BigDecimal v) { this.ratePct = v; }

    public boolean covers(LocalDate date) {
        return !date.isBefore(periodFrom) && !date.isAfter(periodTo);
    }
}
