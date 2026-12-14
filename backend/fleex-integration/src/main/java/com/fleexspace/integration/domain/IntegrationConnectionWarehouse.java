package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/** 连接仓库范围（定案③配对：客户×来源系统×仓库范围）：范围外仓库推单结构化拒绝。 */
@Entity
@Table(name = "int_connection_warehouse",
        uniqueConstraints = @UniqueConstraint(name = "uq_int_conn_warehouse",
                columnNames = {"tenant_id", "connection_id", "warehouse_id"}))
public class IntegrationConnectionWarehouse extends BaseEntity {

    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    public Long getConnectionId() { return connectionId; }
    public void setConnectionId(Long v) { this.connectionId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
}
