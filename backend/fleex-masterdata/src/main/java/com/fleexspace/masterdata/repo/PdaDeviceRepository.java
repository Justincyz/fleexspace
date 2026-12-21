package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.PdaDevice;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/** PDA 设备仓储（OMP 设备管理面 + WMS 扫码面共用，实体在主数据层）。 */
public interface PdaDeviceRepository extends JpaRepository<PdaDevice, Long> {
    Optional<PdaDevice> findByTenantIdAndId(Long tenantId, Long id);
    Optional<PdaDevice> findByTenantIdAndDeviceSerial(Long tenantId, String deviceSerial);
    Page<PdaDevice> findByTenantId(Long tenantId, Pageable pageable);
    Page<PdaDevice> findByTenantIdAndWarehouseId(Long tenantId, Long warehouseId, Pageable pageable);
    Page<PdaDevice> findByTenantIdAndEnabled(Long tenantId, boolean enabled, Pageable pageable);
    Page<PdaDevice> findByTenantIdAndWarehouseIdAndEnabled(
            Long tenantId, Long warehouseId, boolean enabled, Pageable pageable);
}
