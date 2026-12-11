package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 员工-客户责任绑定（P0011 / D0013 / 规格 §8.4）：一客户至多一负责员工、
 * 一员工可绑多客户，客户全部单据责任随绑定走；不设单据责任人字段、
 * 不设认领队列。无绑定行 = 未绑定显式状态（管理员补绑，不阻塞业务）。
 * 客户唯一约束为 DB 兜底，服务层前置校验为第一道防线。
 */
@Entity
@Table(name = "platform_employee_customer_binding",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_platform_employee_customer_binding_customer",
                columnNames = {"tenant_id", "customer_id"}))
public class EmployeeCustomerBinding extends BaseEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getEmployeeId() { return employeeId; }
    public void setEmployeeId(Long employeeId) { this.employeeId = employeeId; }
}
