package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Zone;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ZoneRepository extends JpaRepository<Zone, Long> {
    Optional<Zone> findByTenantIdAndId(Long tenantId, Long id);
    boolean existsByTenantIdAndWarehouseIdAndCode(Long tenantId, Long warehouseId, String code);
    List<Zone> findByTenantIdAndWarehouseId(Long tenantId, Long warehouseId);

    // 首页汇总计数（WP-10 盘点 #4）
    long countByTenantId(Long tenantId);
    long countByTenantIdAndEnabledTrue(Long tenantId);
}
