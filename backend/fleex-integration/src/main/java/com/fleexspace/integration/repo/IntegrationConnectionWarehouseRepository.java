package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.IntegrationConnectionWarehouse;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface IntegrationConnectionWarehouseRepository extends JpaRepository<IntegrationConnectionWarehouse, Long> {
    List<IntegrationConnectionWarehouse> findByTenantIdAndConnectionId(Long tenantId, Long connectionId);
    boolean existsByTenantIdAndConnectionIdAndWarehouseId(Long tenantId, Long connectionId, Long warehouseId);
    void deleteByTenantIdAndConnectionId(Long tenantId, Long connectionId);
}
