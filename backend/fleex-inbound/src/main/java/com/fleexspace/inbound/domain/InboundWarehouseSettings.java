package com.fleexspace.inbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 仓库级入库设置。超收开关（allowOverReceipt）实测只存在于 WMS 设置（批次 K/L 记录）：
 * 关闭时超收直接校验失败；开启时仍须收货员二次确认（TC-WP04-002）。
 * 唯一口径为租户内唯一 (tenant_id, warehouse_id)，与 Flyway 迁移一致（Infra 评审异议①销项）：
 * warehouse_id 不得全局唯一，否则 Hibernate 建库与 Flyway 建库在该约束上分叉。
 */
@Entity
@Table(name = "in_warehouse_settings",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "warehouse_id"}))
public class InboundWarehouseSettings extends BaseEntity {

    @Column(nullable = false)
    private Long warehouseId;

    @Column(nullable = false)
    private boolean allowOverReceipt;

    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public boolean isAllowOverReceipt() { return allowOverReceipt; }
    public void setAllowOverReceipt(boolean v) { this.allowOverReceipt = v; }
}
