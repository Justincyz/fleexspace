package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 受信任设备（规格 §8.3）：账号在某设备完成二次验证后登记信任，
 * 此后该设备登录免二次验证。信任以（账号 × 设备）为粒度。
 */
@Entity
@Table(name = "oms_trusted_device",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "account_id", "device_id"}))
public class TrustedDevice extends BaseEntity {

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "device_id", nullable = false, length = 128)
    private String deviceId;

    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public String getDeviceId() { return deviceId; }
    public void setDeviceId(String deviceId) { this.deviceId = deviceId; }
}
