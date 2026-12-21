package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * PDA 设备注册表（PDA 联动一期，设计 开发文档/PDA联动设计-20261220.md §5.2/§6）：
 * 设备绑定仓库，凭证只存 SHA-256 哈希、明文仅注册回执一次明示；停用即全扫码端点 403。
 */
@Entity
@Table(name = "wms_pda_device",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "device_serial"}))
public class PdaDevice extends BaseEntity {

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;
    @Column(name = "device_serial", nullable = false, length = 128)
    private String deviceSerial;
    @Column(nullable = false, length = 32)
    private String vendor;
    @Column(length = 128)
    private String model;
    @Column(name = "app_version", length = 32)
    private String appVersion;
    @Column(name = "credential_hash", nullable = false, length = 64)
    private String credentialHash;
    @Column(nullable = false)
    private boolean enabled = true;
    @Column(name = "last_heartbeat_at")
    private Instant lastHeartbeatAt;
    @Column(name = "battery_percent")
    private Integer batteryPercent;
    @Column(name = "pending_sync_count")
    private Integer pendingSyncCount;

    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getDeviceSerial() { return deviceSerial; }
    public void setDeviceSerial(String v) { this.deviceSerial = v; }
    public String getVendor() { return vendor; }
    public void setVendor(String v) { this.vendor = v; }
    public String getModel() { return model; }
    public void setModel(String v) { this.model = v; }
    public String getAppVersion() { return appVersion; }
    public void setAppVersion(String v) { this.appVersion = v; }
    public String getCredentialHash() { return credentialHash; }
    public void setCredentialHash(String v) { this.credentialHash = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
    public Instant getLastHeartbeatAt() { return lastHeartbeatAt; }
    public void setLastHeartbeatAt(Instant v) { this.lastHeartbeatAt = v; }
    public Integer getBatteryPercent() { return batteryPercent; }
    public void setBatteryPercent(Integer v) { this.batteryPercent = v; }
    public Integer getPendingSyncCount() { return pendingSyncCount; }
    public void setPendingSyncCount(Integer v) { this.pendingSyncCount = v; }
}
