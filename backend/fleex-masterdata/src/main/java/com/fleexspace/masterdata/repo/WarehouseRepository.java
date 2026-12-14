package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Warehouse;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface WarehouseRepository extends JpaRepository<Warehouse, Long> {
    Optional<Warehouse> findByTenantIdAndId(Long tenantId, Long id);
    Optional<Warehouse> findByTenantIdAndCode(Long tenantId, String code);
    boolean existsByTenantIdAndCode(Long tenantId, String code);
    List<Warehouse> findByTenantId(Long tenantId);

    // 首页汇总计数（WP-10 盘点 #4）
    long countByTenantId(Long tenantId);
    long countByTenantIdAndEnabledTrue(Long tenantId);
}
