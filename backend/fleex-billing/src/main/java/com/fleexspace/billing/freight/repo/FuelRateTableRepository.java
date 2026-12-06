package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.FuelRateTable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface FuelRateTableRepository extends JpaRepository<FuelRateTable, Long> {
    Optional<FuelRateTable> findByTenantIdAndId(Long tenantId, Long id);
}
