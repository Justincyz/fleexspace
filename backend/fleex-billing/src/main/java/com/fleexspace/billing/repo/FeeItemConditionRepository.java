package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.FeeItemCondition;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FeeItemConditionRepository extends JpaRepository<FeeItemCondition, Long> {

    Optional<FeeItemCondition> findByTenantIdAndId(Long tenantId, Long id);

    List<FeeItemCondition> findByTenantId(Long tenantId);
    List<FeeItemCondition> findByTenantIdAndRuleId(Long tenantId, Long ruleId);
    List<FeeItemCondition> findByTenantIdAndRuleIdOrderByIdAsc(Long tenantId, Long ruleId);
}
