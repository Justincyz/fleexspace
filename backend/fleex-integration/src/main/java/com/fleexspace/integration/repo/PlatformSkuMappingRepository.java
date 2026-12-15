package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.PlatformSkuMapping;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlatformSkuMappingRepository extends JpaRepository<PlatformSkuMapping, Long> {
    java.util.List<PlatformSkuMapping> findByTenantIdAndPlatformConnectionId(Long tenantId, Long platformConnectionId);
    java.util.Optional<PlatformSkuMapping> findByTenantIdAndPlatformConnectionIdAndPlatformSku(Long tenantId, Long platformConnectionId, String platformSku);
}
