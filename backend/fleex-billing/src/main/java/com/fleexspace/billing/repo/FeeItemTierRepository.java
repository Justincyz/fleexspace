package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.FeeItemTier;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FeeItemTierRepository extends JpaRepository<FeeItemTier, Long> {

    Optional<FeeItemTier> findByTenantIdAndId(Long tenantId, Long id);

    List<FeeItemTier> findByTenantId(Long tenantId);
    List<FeeItemTier> findByTenantIdAndRuleId(Long tenantId, Long ruleId);
    List<FeeItemTier> findByTenantIdAndRuleIdOrderByIdAsc(Long tenantId, Long ruleId);
}
