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
 * 账单（规格 §5.7 / 批次 M1 实测生命周期，WP-09）：
 * 由已计费费用单汇集生成 → 未对账 →（OMP 审核）→ 对账中 →（OMS 确认，不可撤销）→ 已对账
 * →（OMP 核销）→ 已核销；旁支已废弃（仅未对账/对账中可废弃，废弃后费用单回滚为已计费）。
 * 费用单在账单「生成」时点即转已出账（批次 C 口径）。OMS 侧在 OMP 审核前不可见本账单；
 * 核销状态与金额必须同步 OMS（规格 §5.7 修正口径——领星不同步为实测缺陷，TC-WP09-004 ★）。
 * 汇集的费用单经 FeeDocument.billId 反向关联（同客户同币种，账期 = 汇集单据业务日期 min~max）。
 */
@Entity
@Table(name = "bl_bill")
public class Bill extends BaseEntity {

    public enum Status { UNRECONCILED, RECONCILING, RECONCILED, WRITTEN_OFF, DISCARDED }

    /** 核销进度（由 writtenOffAmount 与 totalAmount 比较派生，OMS 视图同步展示）。 */
    public enum WriteOffState { NONE, PARTIAL, FULL }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long customerId;

    /** 汇集单据同仓时落痕；跨仓汇集为空（账单以客户+币种为汇集维度）。 */
    @Column
    private Long warehouseId;

    @Column(nullable = false, length = 8)
    private String currency;

    @Column(nullable = false)
    private LocalDate periodStart;

    @Column(nullable = false)
    private LocalDate periodEnd;

    /**
     * 账单生成日期（规格 §9.1 日期选择面，契约 OMP v1.0.29）：运营生成时
     * 选定的业务日期，允许选今日、未来日服务端拒绝；请求省略 = 服务端当日。
     * 存量行由迁移第二十四支回填 created_at 日期；列可空仅为存量兼容，
     * 新生成账单恒落值。
     */
    @Column
    private LocalDate generateDate;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal totalAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.UNRECONCILED;

    /** 累计已核销金额（支持部分核销；核满时状态转 WRITTEN_OFF）。 */
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal writtenOffAmount = BigDecimal.ZERO;

    public WriteOffState writeOffState() {
        if (writtenOffAmount == null || writtenOffAmount.signum() <= 0) {
            return WriteOffState.NONE;
        }
        return writtenOffAmount.compareTo(totalAmount) >= 0 ? WriteOffState.FULL : WriteOffState.PARTIAL;
    }

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getCurrency() { return currency; }
    public void setCurrency(String v) { this.currency = v; }
    public LocalDate getPeriodStart() { return periodStart; }
    public void setPeriodStart(LocalDate v) { this.periodStart = v; }
    public LocalDate getPeriodEnd() { return periodEnd; }
    public void setPeriodEnd(LocalDate v) { this.periodEnd = v; }
    public LocalDate getGenerateDate() { return generateDate; }
    public void setGenerateDate(LocalDate v) { this.generateDate = v; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal v) { this.totalAmount = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public BigDecimal getWrittenOffAmount() { return writtenOffAmount; }
    public void setWrittenOffAmount(BigDecimal v) { this.writtenOffAmount = v; }
}
