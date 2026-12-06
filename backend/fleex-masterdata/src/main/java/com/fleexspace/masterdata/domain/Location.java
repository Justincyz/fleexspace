package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 库位（规格 §4.1）：库存落位最小单元。
 * systemVirtual = 系统虚拟库位（异常/暂存用，如 Virtual_Location），异常落点体系的基础（规格 §1.2 第一原则）。
 */
@Entity
@Table(name = "md_location",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "zone_id", "code"}))
public class Location extends BaseEntity {

    @Column(name = "zone_id", nullable = false)
    private Long zoneId;

    @Column(nullable = false, length = 32)
    private String code;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "system_virtual", nullable = false)
    private boolean systemVirtual = false;

    public Long getZoneId() { return zoneId; }
    public void setZoneId(Long zoneId) { this.zoneId = zoneId; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isSystemVirtual() { return systemVirtual; }
    public void setSystemVirtual(boolean systemVirtual) { this.systemVirtual = systemVirtual; }
}
