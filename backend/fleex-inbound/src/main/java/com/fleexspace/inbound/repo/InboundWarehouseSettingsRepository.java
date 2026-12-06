package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundWarehouseSettings;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface InboundWarehouseSettingsRepository extends JpaRepository<InboundWarehouseSettings, Long> {

    Optional<InboundWarehouseSettings> findByTenantIdAndWarehouseId(Long tenantId, Long warehouseId);
}
