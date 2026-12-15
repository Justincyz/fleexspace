package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.PlatformLocationMapping;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlatformLocationMappingRepository extends JpaRepository<PlatformLocationMapping, Long> {
    java.util.List<PlatformLocationMapping> findByTenantIdAndPlatformConnectionId(Long tenantId, Long platformConnectionId);
    java.util.Optional<PlatformLocationMapping> findByTenantIdAndPlatformConnectionIdAndPlatformLocationId(Long tenantId, Long platformConnectionId, String platformLocationId);
}
