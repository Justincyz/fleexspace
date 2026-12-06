package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.FuelRateRow;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FuelRateRowRepository extends JpaRepository<FuelRateRow, Long> {
    List<FuelRateRow> findByTenantIdAndTableId(Long tenantId, Long tableId);
    List<FuelRateRow> findByTenantIdAndTableIdOrderByPeriodFromAsc(Long tenantId, Long tableId);
}
