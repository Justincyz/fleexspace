package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * PDA 设备绑定令牌（一次性）：OMP 后台生成二维码、设备扫码注册时消费。
 * 只存 SHA-256 哈希；过期/已消费一律拒绝（400），不静默放行。
 * OMP 签发端点 POST /api/omp/pda/bind-tokens（backend/README §128）；
 * 列表/撤销面深挖三十八轮 §158（元数据不回显明文/哈希、撤销即失效）。
 */
@Entity
@Table(name = "wms_pda_bind_token")
public class PdaBindToken extends BaseEntity {

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;
    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    @Column(name = "consumed_at")
    private Instant consumedAt;
    @Column(name = "consumed_device_id")
    private Long consumedDeviceId;
    /** 深挖三十八轮：OMP 撤销留痕（撤销即失效，注册拒绝）；与 consumed 互斥。 */
    @Column(name = "revoked_at")
    private Instant revokedAt;
    @Column(name = "revoked_by", length = 64)
    private String revokedBy;

    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getTokenHash() { return tokenHash; }
    public void setTokenHash(String v) { this.tokenHash = v; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant v) { this.expiresAt = v; }
    public Instant getConsumedAt() { return consumedAt; }
    public void setConsumedAt(Instant v) { this.consumedAt = v; }
    public Long getConsumedDeviceId() { return consumedDeviceId; }
    public void setConsumedDeviceId(Long v) { this.consumedDeviceId = v; }
    public Instant getRevokedAt() { return revokedAt; }
    public void setRevokedAt(Instant v) { this.revokedAt = v; }
    public String getRevokedBy() { return revokedBy; }
    public void setRevokedBy(String v) { this.revokedBy = v; }
}
