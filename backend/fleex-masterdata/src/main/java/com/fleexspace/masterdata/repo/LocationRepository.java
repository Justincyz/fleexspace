package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Location;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LocationRepository extends JpaRepository<Location, Long> {
    Optional<Location> findByTenantIdAndId(Long tenantId, Long id);
    boolean existsByTenantIdAndZoneIdAndCode(Long tenantId, Long zoneId, String code);
    List<Location> findByTenantIdAndZoneId(Long tenantId, Long zoneId);
}
