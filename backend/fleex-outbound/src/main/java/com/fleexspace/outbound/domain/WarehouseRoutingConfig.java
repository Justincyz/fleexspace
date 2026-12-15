package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 多仓选仓配置（决策 D0018 / 规格 §5.9，第一阶段配置化）：
 * 按客户一份——策略开关、比较用承运商（USPS/UPS 等）、仓库优先级
 * （warehouseId 逗号序列表，同 zone 时靠前者优先）。停用时回落
 * 既有指定仓口径；配置变更留痕（updated_by/updated_at）。
 */
@Entity
@Table(name = "out_warehouse_routing_config",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "customer_id"}))
public class WarehouseRoutingConfig extends BaseEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private boolean enabled;

    /** 比较用承运商编码（zone 表按此承运商取数），如 USPS / UPS。 */
    @Column(name = "carrier_code", nullable = false, length = 32)
    private String carrierCode;

    /** 仓库优先级：warehouseId 逗号序列表（同 zone 定序；未列仓排在已列之后按 id 升序）。 */
    @Column(name = "priority_warehouse_ids", length = 1024)
    private String priorityWarehouseIds;

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
    public String getCarrierCode() { return carrierCode; }
    public void setCarrierCode(String v) { this.carrierCode = v; }
    public String getPriorityWarehouseIds() { return priorityWarehouseIds; }
    public void setPriorityWarehouseIds(String v) { this.priorityWarehouseIds = v; }
}
