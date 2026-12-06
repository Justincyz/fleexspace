package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.FreightZoneRow;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FreightZoneRowRepository extends JpaRepository<FreightZoneRow, Long> {
    List<FreightZoneRow> findByTenantIdAndFreightIdOrderBySortOrderAsc(Long tenantId, Long freightId);
    long countByTenantIdAndFreightId(Long tenantId, Long freightId);
    void deleteByTenantIdAndFreightId(Long tenantId, Long freightId);
}
