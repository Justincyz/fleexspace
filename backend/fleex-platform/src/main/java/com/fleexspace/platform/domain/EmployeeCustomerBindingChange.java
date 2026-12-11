package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * 客户负责员工绑定变更留痕（P0011 §五）：每次绑/改绑/解绑/停用转交逐条落痕，
 * 同一次停用整批转交共用 transferBatchNo。只增不改。
 */
@Entity
@Table(name = "platform_employee_customer_binding_change")
public class EmployeeCustomerBindingChange extends BaseEntity {

    public enum Trigger {
        MANUAL_BIND,
        MANUAL_REBIND,
        MANUAL_UNBIND,
        DISABLE_TRANSFER,
        EMERGENCY_DISABLE_TRANSFER
    }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "from_employee_id")
    private Long fromEmployeeId;

    @Column(name = "to_employee_id")
    private Long toEmployeeId;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 32)
    private Trigger trigger;

    @Column(name = "transfer_batch_no", length = 64)
    private String transferBatchNo;

    @Column(name = "operator_account", length = 64)
    private String operatorAccount;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getFromEmployeeId() { return fromEmployeeId; }
    public void setFromEmployeeId(Long fromEmployeeId) { this.fromEmployeeId = fromEmployeeId; }
    public Long getToEmployeeId() { return toEmployeeId; }
    public void setToEmployeeId(Long toEmployeeId) { this.toEmployeeId = toEmployeeId; }
    public Trigger getTrigger() { return trigger; }
    public void setTrigger(Trigger trigger) { this.trigger = trigger; }
    public String getTransferBatchNo() { return transferBatchNo; }
    public void setTransferBatchNo(String transferBatchNo) { this.transferBatchNo = transferBatchNo; }
    public String getOperatorAccount() { return operatorAccount; }
    public void setOperatorAccount(String operatorAccount) { this.operatorAccount = operatorAccount; }
}
