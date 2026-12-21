package com.fleexspace.api.wms.pda;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * PDA 扫码动作留痕 + 幂等键（设计 §4）：(deviceId, clientActionId) 唯一，
 * 重发/离线补传命中回原回执 duplicate=true，不重复落业务动作；
 * 审计双记 employeeAccount + deviceId（承接审计口径）。
 */
@Entity
@Table(name = "wms_pda_scan_action",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "device_id", "client_action_id"}))
public class PdaScanAction extends BaseEntity {

    @Column(name = "device_id", nullable = false)
    private Long deviceId;
    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;
    @Column(name = "client_action_id", nullable = false, length = 128)
    private String clientActionId;
    @Column(nullable = false, length = 32)
    private String action;
    @Column(nullable = false, length = 256)
    private String barcode;
    @Column(name = "ref_id")
    private Long refId;
    @Column(nullable = false, length = 32)
    private String result;
    @Column(length = 512)
    private String message;
    @Column(name = "employee_account", length = 64)
    private String employeeAccount;
    @Column(name = "scanned_at")
    private Instant scannedAt;

    public Long getDeviceId() { return deviceId; }
    public void setDeviceId(Long v) { this.deviceId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getClientActionId() { return clientActionId; }
    public void setClientActionId(String v) { this.clientActionId = v; }
    public String getAction() { return action; }
    public void setAction(String v) { this.action = v; }
    public String getBarcode() { return barcode; }
    public void setBarcode(String v) { this.barcode = v; }
    public Long getRefId() { return refId; }
    public void setRefId(Long v) { this.refId = v; }
    public String getResult() { return result; }
    public void setResult(String v) { this.result = v; }
    public String getMessage() { return message; }
    public void setMessage(String v) { this.message = v; }
    public String getEmployeeAccount() { return employeeAccount; }
    public void setEmployeeAccount(String v) { this.employeeAccount = v; }
    public Instant getScannedAt() { return scannedAt; }
    public void setScannedAt(Instant v) { this.scannedAt = v; }
}
