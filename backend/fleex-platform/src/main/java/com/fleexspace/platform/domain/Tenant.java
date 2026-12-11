package com.fleexspace.platform.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * 租户（WP-01）。一期单租户先行，但租户实体与全表 tenant_id 口径先落地（总控 B1 红线）。
 * 租户自身不挂 tenant_id，其 id 即各业务表的 tenant_id 取值。
 */
@Entity
@Table(name = "platform_tenant", uniqueConstraints = @UniqueConstraint(columnNames = "code"))
public class Tenant {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 32, updatable = false)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(nullable = false, length = 16)
    private String status = "ACTIVE";

    /** 客户代码生成前缀（实测样式如 5PAE + 序号），每租户可配 */
    @Column(name = "customer_code_prefix", nullable = false, length = 16)
    private String customerCodePrefix = "5PAE";

    /** 兜底责任管理员员工 id（P0011 租户级配置）：可空 = 尚未指定，停用转交无目标时拦截先指定。 */
    @Column(name = "responsibility_fallback_employee_id")
    private Long responsibilityFallbackEmployeeId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getCustomerCodePrefix() { return customerCodePrefix; }
    public void setCustomerCodePrefix(String customerCodePrefix) { this.customerCodePrefix = customerCodePrefix; }
    public Long getResponsibilityFallbackEmployeeId() { return responsibilityFallbackEmployeeId; }
    public void setResponsibilityFallbackEmployeeId(Long v) { this.responsibilityFallbackEmployeeId = v; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
