package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Zone;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ZoneRepository extends JpaRepository<Zone, Long> {
    boolean existsByTenantIdAndWarehouseIdAndCode(Long tenantId, Long warehouseId, String code);
    List<Zone> findByTenantIdAndWarehouseId(Long tenantId, Long warehouseId);
}
