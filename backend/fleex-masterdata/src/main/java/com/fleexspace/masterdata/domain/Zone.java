package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 库区（规格 §4.1）：一仓多区，类型 = 存储区-正品区 / 次品区。
 * systemVirtual = 系统虚拟库区（如 Virtual_Zone，异常/暂存用）：不可删、不可被业务误选（TC-WP02-009）。
 */
@Entity
@Table(name = "md_zone",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "warehouse_id", "code"}))
public class Zone extends BaseEntity {

    public enum ZoneType {
        /** 存储区-正品区 */
        POSITIVE,
        /** 次品区 */
        DEFECTIVE
    }

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Column(nullable = false, length = 32)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ZoneType type;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "system_virtual", nullable = false)
    private boolean systemVirtual = false;

    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long warehouseId) { this.warehouseId = warehouseId; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public ZoneType getType() { return type; }
    public void setType(ZoneType type) { this.type = type; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isSystemVirtual() { return systemVirtual; }
    public void setSystemVirtual(boolean systemVirtual) { this.systemVirtual = systemVirtual; }
}
