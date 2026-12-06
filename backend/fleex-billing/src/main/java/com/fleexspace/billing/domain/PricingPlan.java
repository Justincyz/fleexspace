package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 总报价方案（规格 §7.1）：费用项集合 + 物流费集合（WP-08）+ 仓租表，打包绑定「客户 × 仓库 × 有效期」，须审核后生效。
 * 同一客户 × 同一仓库 × 同一时段只允许一份同类型（应收/应付）方案（硬约束，保存/审核时拦截）。
 * 应付方案与应收方案同表管理（类型区分）；费用项主数据共享、两侧分别组价（规格 §7.1）。
 * 无删除/停用：只有「更新」（已审核方案改内容、保持已审核）与「废弃」（须计费影响确认）（TC-WP07-002）。
 * 到期口径（复刻修正，TC-WP07-016）：到期后状态自动转 EXPIRED 并预警，不得出现「状态已审核却未计费」的分裂；
 * 计费按业务日期落入的生效期取价（TC-WP07-001）。
 */
@Entity
@Table(name = "bl_pricing_plan")
public class PricingPlan extends BaseEntity {

    public enum Type {
        /** 应收（向客户收费） */
        RECEIVABLE,
        /** 应付（成本侧） */
        PAYABLE
    }

    public enum Status {
        /** 待审核（草稿，不计费） */
        DRAFT,
        /** 已审核（生效中） */
        APPROVED,
        /** 已废弃（终态） */
        DISCARDED,
        /** 已过期（有效期已过，自动流转 + 预警，TC-WP07-016） */
        EXPIRED
    }

    @Column(nullable = false, length = 32)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Type type = Type.RECEIVABLE;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Column(nullable = false, length = 8)
    private String currency = "USD";

    @Column(name = "valid_from", nullable = false)
    private LocalDate validFrom;

    @Column(name = "valid_to", nullable = false)
    private LocalDate validTo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.DRAFT;

    /** 方案级燃油 %（与附加费式燃油二选一，WP-08 物流费计费时使用；本包只落字段）。 */
    @Column(name = "fuel_pct", precision = 19, scale = 6)
    private BigDecimal fuelPct;

    public String getCode() { return code; }
    public void setCode(String v) { this.code = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public Type getType() { return type; }
    public void setType(Type v) { this.type = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getCurrency() { return currency; }
    public void setCurrency(String v) { this.currency = v; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate v) { this.validFrom = v; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate v) { this.validTo = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public BigDecimal getFuelPct() { return fuelPct; }
    public void setFuelPct(BigDecimal v) { this.fuelPct = v; }

    /** 业务日期是否落在有效期内（含首尾）。 */
    public boolean covers(LocalDate date) {
        return !date.isBefore(validFrom) && !date.isAfter(validTo);
    }
}
