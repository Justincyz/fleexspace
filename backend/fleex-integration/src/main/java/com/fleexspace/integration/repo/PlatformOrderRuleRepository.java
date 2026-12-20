package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.PlatformOrderRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PlatformOrderRuleRepository extends JpaRepository<PlatformOrderRule, Long> {
    List<PlatformOrderRule> findByTenantIdAndCustomerIdOrderByPriorityAscIdAsc(
            Long tenantId, Long customerId);

    Optional<PlatformOrderRule> findByTenantIdAndId(Long tenantId, Long id);
}
