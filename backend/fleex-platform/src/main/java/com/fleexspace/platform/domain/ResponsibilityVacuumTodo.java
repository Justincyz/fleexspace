package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 数据范围真空待办（P0011 紧急停用落点）：紧急停用绕过唯一可见/目标不可达
 * 拦截时逐项落本队列——责任人 = 转交目标或兜底继任，绑定客户/仓库与维度，
 * 扩数据范围后 resolve 出清。异常必有落点：物理对象 + 可见队列/责任人 +
 * 出清路径，不借预警规则模型伪造规则。
 */
@Entity
@Table(name = "platform_responsibility_vacuum_todo")
public class ResponsibilityVacuumTodo extends BaseEntity {

    public enum Dimension { WMS_WAREHOUSE, OMP_WAREHOUSE, VISIBLE_CUSTOMER }

    public enum Status { PENDING, RESOLVED }

    /** 待办责任人（转交目标或兜底继任员工 id）。 */
    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    @Column(name = "customer_id")
    private Long customerId;

    @Column(name = "warehouse_id")
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Dimension dimension;

    @Column(nullable = false, length = 512)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING;

    @Column(name = "resolved_by", length = 64)
    private String resolvedBy;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    public Long getEmployeeId() { return employeeId; }
    public void setEmployeeId(Long employeeId) { this.employeeId = employeeId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long warehouseId) { this.warehouseId = warehouseId; }
    public Dimension getDimension() { return dimension; }
    public void setDimension(Dimension dimension) { this.dimension = dimension; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getResolvedBy() { return resolvedBy; }
    public void setResolvedBy(String resolvedBy) { this.resolvedBy = resolvedBy; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }
}
