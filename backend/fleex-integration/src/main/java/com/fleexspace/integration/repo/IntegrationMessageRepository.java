package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.IntegrationMessage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface IntegrationMessageRepository extends JpaRepository<IntegrationMessage, Long> {
    Optional<IntegrationMessage> findByTenantIdAndId(Long tenantId, Long id);
    Optional<IntegrationMessage> findByTenantIdAndDedupKey(Long tenantId, String dedupKey);
    List<IntegrationMessage> findByTenantIdOrderByIdDesc(Long tenantId);
    List<IntegrationMessage> findByTenantIdAndDirectionAndStatusAndNextRetryAtLessThanEqualOrderByIdAsc(
            Long tenantId, IntegrationMessage.Direction direction, IntegrationMessage.Status status, Instant due);
    List<IntegrationMessage> findByTenantIdAndDirectionAndStatusOrderByIdAsc(
            Long tenantId, IntegrationMessage.Direction direction, IntegrationMessage.Status status);
}
