package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.WarningRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface WarningRuleRepository extends JpaRepository<WarningRule, Long> {

    Optional<WarningRule> findByTenantIdAndId(Long tenantId, Long id);

    List<WarningRule> findByTenantIdOrderByIdAsc(Long tenantId);

    /** 评估入口：仅启用规则参与命中判定（停用规则不产生消息）。 */
    List<WarningRule> findByTenantIdAndEnabledTrueOrderByIdAsc(Long tenantId);
}
