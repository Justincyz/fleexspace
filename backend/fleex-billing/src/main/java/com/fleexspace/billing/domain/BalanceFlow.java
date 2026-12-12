package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 客户资金流水（WP-09）：一切余额变动的唯一落账记录——费用计费过账、手动调整出账过账、
 * 重新计费差额、充值入账。逐笔带变动后余额（balanceAfter），余额链可逐笔复算
 * （TC-WP09-013：OMS 资金流水与 OMP 逐项一致——两端同读本表，不存在第二口径）。
 * amount 为带符号变动额（扣费为负、入账为正）。
 */
@Entity
@Table(name = "bl_balance_flow")
public class BalanceFlow extends BaseEntity {

    public enum Type {
        /** 费用单计费过账（已计费时点，金额 = −结算金额）。 */
        FEE_CHARGE,
        /** 手动调整金额在费用单出账（账单生成）时合并过账（批次 I 口径；OMS 流水显示「费用补收」类）。 */
        ADJUSTMENT_CHARGE,
        /** 账单废弃回滚已过账的调整金额（与 ADJUSTMENT_CHARGE 等额反向）。 */
        ADJUSTMENT_REVERSAL,
        /** 通用费用记录随账单汇集出账时过账（D0003；与调整行同口径，未出账不扣款）。 */
        GENERIC_FEE_CHARGE,
        /** 账单废弃回滚已过账的通用费用（与 GENERIC_FEE_CHARGE 等额反向）。 */
        GENERIC_FEE_REVERSAL,
        /** 重新计费差额轧差（新结算 − 旧结算的反向过账，可正可负）。 */
        RECALC_DELTA,
        /** 充值审核通过入账。 */
        RECHARGE_CREDIT
    }

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false, length = 8)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Type type;

    @Column(nullable = false, precision = 19, scale = 6)
    private BigDecimal amount;

    @Column(nullable = false, precision = 19, scale = 6)
    private BigDecimal balanceAfter;

    /** 来源类型：FEE_DOCUMENT / BILL / RECHARGE_ORDER / GENERIC_FEE_RECORD。 */
    @Column(length = 24)
    private String refType;

    @Column
    private Long refId;

    @Column(length = 32)
    private String refDocNo;

    @Column(length = 512)
    private String note;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public String getCurrency() { return currency; }
    public void setCurrency(String v) { this.currency = v; }
    public Type getType() { return type; }
    public void setType(Type v) { this.type = v; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal v) { this.amount = v; }
    public BigDecimal getBalanceAfter() { return balanceAfter; }
    public void setBalanceAfter(BigDecimal v) { this.balanceAfter = v; }
    public String getRefType() { return refType; }
    public void setRefType(String v) { this.refType = v; }
    public Long getRefId() { return refId; }
    public void setRefId(Long v) { this.refId = v; }
    public String getRefDocNo() { return refDocNo; }
    public void setRefDocNo(String v) { this.refDocNo = v; }
    public String getNote() { return note; }
    public void setNote(String v) { this.note = v; }
}
