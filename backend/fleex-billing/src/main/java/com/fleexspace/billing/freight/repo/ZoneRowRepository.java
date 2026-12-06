package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.ZoneRow;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ZoneRowRepository extends JpaRepository<ZoneRow, Long> {
    List<ZoneRow> findByTenantIdAndSchemeIdOrderBySortOrderAsc(Long tenantId, Long schemeId);
    long countByTenantIdAndSchemeId(Long tenantId, Long schemeId);
    void deleteByTenantIdAndSchemeId(Long tenantId, Long schemeId);
}
