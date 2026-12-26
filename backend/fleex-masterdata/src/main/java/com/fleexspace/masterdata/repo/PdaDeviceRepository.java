package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.PdaDevice;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

/** PDA 设备仓储（OMP 设备管理面 + WMS 扫码面共用，实体在主数据层）。 */
public interface PdaDeviceRepository extends JpaRepository<PdaDevice, Long> {
    Optional<PdaDevice> findByTenantIdAndId(Long tenantId, Long id);
    Optional<PdaDevice> findByTenantIdAndDeviceSerial(Long tenantId, String deviceSerial);
    Page<PdaDevice> findByTenantId(Long tenantId, Pageable pageable);
    Page<PdaDevice> findByTenantIdAndWarehouseId(Long tenantId, Long warehouseId, Pageable pageable);
    Page<PdaDevice> findByTenantIdAndEnabled(Long tenantId, boolean enabled, Pageable pageable);

    /**
     * 深挖二十九轮：心跳原子条件更新——enabled=true 且 credential_hash 匹配
     * 才更新心跳字段，返回行数 0 即停用/凭证不符（调用方 403）。此前
     * load-modify-save 全实体 merge，并发停用/轮换会被心跳旧快照覆盖复活。
     */
    @Modifying
    @Query("update PdaDevice e set e.appVersion = :appVersion, e.batteryPercent = :batteryPercent, "
            + "e.pendingSyncCount = :pendingSyncCount, e.lastHeartbeatAt = :heartbeatAt, "
            + "e.updatedAt = :heartbeatAt "
            + "where e.tenantId = :tenantId and e.id = :id and e.enabled = true "
            + "and e.credentialHash = :credentialHash")
    int updateHeartbeatIfEnabled(@Param("tenantId") Long tenantId, @Param("id") Long id,
                                 @Param("credentialHash") String credentialHash,
                                 @Param("appVersion") String appVersion,
                                 @Param("batteryPercent") Integer batteryPercent,
                                 @Param("pendingSyncCount") Integer pendingSyncCount,
                                 @Param("heartbeatAt") Instant heartbeatAt);
    Page<PdaDevice> findByTenantIdAndWarehouseIdAndEnabled(
            Long tenantId, Long warehouseId, boolean enabled, Pageable pageable);
}
