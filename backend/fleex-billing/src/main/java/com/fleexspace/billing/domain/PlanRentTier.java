package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** 仓租库龄分档（规格 §7.3）：库龄自上架日为第 1 天；ageToDay 为空 = 该档起无上限。 */
@Entity
@Table(name = "bl_plan_rent_tier")
public class PlanRentTier extends BaseEntity {

    @Column(name = "rent_table_id", nullable = false)
    private Long rentTableId;

    @Column(name = "age_from_day", nullable = false)
    private int ageFromDay;

    @Column(name = "age_to_day")
    private Integer ageToDay;

    public Long getRentTableId() { return rentTableId; }
    public void setRentTableId(Long v) { this.rentTableId = v; }
    public int getAgeFromDay() { return ageFromDay; }
    public void setAgeFromDay(int v) { this.ageFromDay = v; }
    public Integer getAgeToDay() { return ageToDay; }
    public void setAgeToDay(Integer v) { this.ageToDay = v; }

    public boolean containsAge(int ageDays) {
        return ageDays >= ageFromDay && (ageToDay == null || ageDays <= ageToDay);
    }
}
