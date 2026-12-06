package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.FeeItemRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FeeItemRuleRepository extends JpaRepository<FeeItemRule, Long> {

    Optional<FeeItemRule> findByTenantIdAndId(Long tenantId, Long id);

    List<FeeItemRule> findByTenantId(Long tenantId);
    List<FeeItemRule> findByTenantIdAndFeeItemIdOrderBySortOrderAsc(Long tenantId, Long feeItemId);
}
