package com.fleexspace.billing.freight.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalDate;
import java.time.MonthDay;

/**
 * 附加费生效日期窗（规格 §7.5，补丁 P0002）：0 至多个区间，含首尾，按仓库时区、
 * 以计费日期（物流费附加费 = 出库完成日）判定；落在任一区间外不计费且不生成费用行。
 * 跨年窗（起月日 > 止月日，如旺季 11-15 → 次年 01-15）按月日循环语义判定（SEUR 式旺季窗）。
 */
@Entity
@Table(name = "bl_surcharge_window")
public class SurchargeWindow extends BaseEntity {

    @Column(name = "surcharge_id", nullable = false)
    private Long surchargeId;

    @Column(name = "from_date", nullable = false)
    private LocalDate fromDate;

    @Column(name = "to_date", nullable = false)
    private LocalDate toDate;

    public Long getSurchargeId() { return surchargeId; }
    public void setSurchargeId(Long v) { this.surchargeId = v; }
    public LocalDate getFromDate() { return fromDate; }
    public void setFromDate(LocalDate v) { this.fromDate = v; }
    public LocalDate getToDate() { return toDate; }
    public void setToDate(LocalDate v) { this.toDate = v; }

    /** 计费日期是否落在窗内（含首尾；跨年窗按月日循环）。 */
    public boolean contains(LocalDate billingDate) {
        if (!fromDate.isAfter(toDate)) {
            return !billingDate.isBefore(fromDate) && !billingDate.isAfter(toDate);
        }
        MonthDay md = MonthDay.from(billingDate);
        return !md.isBefore(MonthDay.from(fromDate)) || !md.isAfter(MonthDay.from(toDate));
    }
}
