package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.IntegrationConnection;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface IntegrationConnectionRepository extends JpaRepository<IntegrationConnection, Long> {
    Optional<IntegrationConnection> findByTenantIdAndId(Long tenantId, Long id);
    Optional<IntegrationConnection> findByAppKey(String appKey);
    List<IntegrationConnection> findByTenantIdOrderByIdDesc(Long tenantId);
    boolean existsByTenantIdAndCustomerIdAndSourceSystemCodeAndEnvironment(Long tenantId, Long customerId,
            String sourceSystemCode, com.fleexspace.integration.canonical.IntegrationCanonical.Environment environment);
}
