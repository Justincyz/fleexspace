package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.WarehouseRoutingConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface WarehouseRoutingConfigRepository extends JpaRepository<WarehouseRoutingConfig, Long> {

    Optional<WarehouseRoutingConfig> findByTenantIdAndCustomerId(Long tenantId, Long customerId);
}
