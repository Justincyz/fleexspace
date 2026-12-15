package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.PlatformConnection;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlatformConnectionRepository extends JpaRepository<PlatformConnection, Long> {
    java.util.Optional<PlatformConnection> findByTenantIdAndId(Long tenantId, Long id);
    java.util.List<PlatformConnection> findByTenantIdOrderByIdDesc(Long tenantId);
    java.util.List<PlatformConnection> findByTenantIdAndStatus(Long tenantId, PlatformConnection.Status status);
    java.util.Optional<PlatformConnection> findByPlatformCodeAndShopCode(String platformCode, String shopCode);
    boolean existsByTenantIdAndCustomerIdAndPlatformCodeAndShopCode(Long tenantId, Long customerId, String platformCode, String shopCode);
    java.util.Optional<PlatformConnection> findByTenantIdAndIntegrationConnectionId(Long tenantId, Long integrationConnectionId);
}
