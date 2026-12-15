package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.DashboardConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface DashboardConfigRepository extends JpaRepository<DashboardConfig, Long> {

    Optional<DashboardConfig> findByTenantIdAndEndCodeAndOwnerKey(
            Long tenantId, String endCode, String ownerKey);
}
