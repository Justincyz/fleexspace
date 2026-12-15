package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 平台位置映射（规格 §11.1.6.1 仓库配对）：平台 location/仓 ↔ 系统仓。
 * 决定订单分仓落点与库存回写来源仓；配对缺失订单进池拦截 +
 * 异常落点（PAIRING_MISSING），不猜仓。
 */
@Entity
@Table(name = "int_platform_location_mapping",
        uniqueConstraints = @UniqueConstraint(name = "uq_int_platform_location",
                columnNames = {"tenant_id", "platform_connection_id", "platform_location_id"}))
public class PlatformLocationMapping extends BaseEntity {

    public enum Status { ACTIVE, DISABLED }

    @Column(name = "platform_connection_id", nullable = false)
    private Long platformConnectionId;

    @Column(name = "platform_location_id", nullable = false, length = 256)
    private String platformLocationId;

    @Column(name = "platform_location_code", length = 128)
    private String platformLocationCode;

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.ACTIVE;

    public Long getPlatformConnectionId() { return platformConnectionId; }
    public void setPlatformConnectionId(Long v) { this.platformConnectionId = v; }
    public String getPlatformLocationId() { return platformLocationId; }
    public void setPlatformLocationId(String v) { this.platformLocationId = v; }
    public String getPlatformLocationCode() { return platformLocationCode; }
    public void setPlatformLocationCode(String v) { this.platformLocationCode = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
}
