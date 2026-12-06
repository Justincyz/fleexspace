package com.fleexspace.billing.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.util.HashSet;
import java.util.Set;

/**
 * 计费全局设置（租户级一行，规格 §7 / 批次 E §E4 全局设置关键值）：
 * - 前置计费开关（TC-WP07-025）：开启后 FBA 退货入库/出库/换标单在提交时按报价方案预扣，
 *   完结时按实际数据实扣并与预扣轧差（多退少补）；可指定客户开启（preChargeCustomerIds 为空 = 全客户）。
 *   预扣/轧差的执行属费用单生命周期（WP-09），本包落设置与口径校验。
 * - 仓租按实际操作批次计：仓租以库存批次（上架批次）为计费粒度（RentService 口径，恒为批次口径，无开关）。
 */
@Entity
@Table(name = "bl_billing_settings",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id"}))
public class BillingSettings extends BaseEntity {

    @Column(name = "pre_charge_enabled", nullable = false)
    private boolean preChargeEnabled = false;

    /** 前置计费指定客户（空集 = 开关开启时对全客户生效）。 */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "bl_billing_settings_pre_charge_customers",
            joinColumns = @JoinColumn(name = "settings_id"))
    @Column(name = "customer_id")
    private Set<Long> preChargeCustomerIds = new HashSet<>();

    public boolean isPreChargeEnabled() { return preChargeEnabled; }
    public void setPreChargeEnabled(boolean v) { this.preChargeEnabled = v; }
    public Set<Long> getPreChargeCustomerIds() { return preChargeCustomerIds; }
    public void setPreChargeCustomerIds(Set<Long> v) { this.preChargeCustomerIds = v; }

    /** 某客户是否启用前置计费。 */
    public boolean preChargeAppliesTo(Long customerId) {
        return preChargeEnabled
                && (preChargeCustomerIds.isEmpty() || preChargeCustomerIds.contains(customerId));
    }
}
