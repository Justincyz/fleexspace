package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.util.HashSet;
import java.util.Set;

/**
 * 员工（规格 §4.1）：OMP/WMS 共用账号体系。
 * 可见范围 visibleWarehouses / visibleCustomers 为数据范围骨架（WP-01）。
 */
@Entity
@Table(name = "platform_employee",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "account"}))
public class Employee extends BaseEntity {

    public enum Status { ENABLED, DISABLED }

    @Column(nullable = false, length = 64, updatable = false)
    private String account;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(name = "role_id")
    private Long roleId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.ENABLED;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "platform_employee_visible_warehouses",
            joinColumns = @JoinColumn(name = "employee_id"))
    @Column(name = "warehouse_id")
    private Set<Long> visibleWarehouseIds = new HashSet<>();

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "platform_employee_visible_customers",
            joinColumns = @JoinColumn(name = "employee_id"))
    @Column(name = "customer_id")
    private Set<Long> visibleCustomerIds = new HashSet<>();

    public String getAccount() { return account; }
    public void setAccount(String account) { this.account = account; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public Long getRoleId() { return roleId; }
    public void setRoleId(Long roleId) { this.roleId = roleId; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Set<Long> getVisibleWarehouseIds() { return visibleWarehouseIds; }
    public void setVisibleWarehouseIds(Set<Long> v) { this.visibleWarehouseIds = v; }
    public Set<Long> getVisibleCustomerIds() { return visibleCustomerIds; }
    public void setVisibleCustomerIds(Set<Long> v) { this.visibleCustomerIds = v; }
}
