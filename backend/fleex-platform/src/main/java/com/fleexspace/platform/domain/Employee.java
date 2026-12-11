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
 * 数据范围三维（规格 §8.2，复核 F10）：WMS 可见仓 / OMP 可见仓 / 可见客户，
 * 三维独立配置、互不串扰；两端可见仓不得并成一套白名单共用。
 * 约定：某维集合为空 = 该维不限制（全部可见）；非空 = 仅集合内可见。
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

    /** 直属上级员工 id（P0011）：可空 = 未设上级；防环/启用校验在服务层。 */
    @Column(name = "superior_employee_id")
    private Long superiorEmployeeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.ENABLED;

    /** 数据范围维度一：WMS 可见仓（按作业仓，规格 §8.2） */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "platform_employee_wms_warehouses",
            joinColumns = @JoinColumn(name = "employee_id"))
    @Column(name = "warehouse_id")
    private Set<Long> wmsVisibleWarehouseIds = new HashSet<>();

    /** 数据范围维度二：OMP 可见仓（按监管范围，与 WMS 维独立配置，规格 §8.2） */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "platform_employee_omp_warehouses",
            joinColumns = @JoinColumn(name = "employee_id"))
    @Column(name = "warehouse_id")
    private Set<Long> ompVisibleWarehouseIds = new HashSet<>();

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
    public Long getSuperiorEmployeeId() { return superiorEmployeeId; }
    public void setSuperiorEmployeeId(Long superiorEmployeeId) { this.superiorEmployeeId = superiorEmployeeId; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Set<Long> getWmsVisibleWarehouseIds() { return wmsVisibleWarehouseIds; }
    public void setWmsVisibleWarehouseIds(Set<Long> v) { this.wmsVisibleWarehouseIds = v; }
    public Set<Long> getOmpVisibleWarehouseIds() { return ompVisibleWarehouseIds; }
    public void setOmpVisibleWarehouseIds(Set<Long> v) { this.ompVisibleWarehouseIds = v; }
    public Set<Long> getVisibleCustomerIds() { return visibleCustomerIds; }
    public void setVisibleCustomerIds(Set<Long> v) { this.visibleCustomerIds = v; }
}
