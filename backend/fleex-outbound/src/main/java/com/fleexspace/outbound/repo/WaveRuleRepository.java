package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.WaveRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface WaveRuleRepository extends JpaRepository<WaveRule, Long> {

    Optional<WaveRule> findByTenantIdAndId(Long tenantId, Long id);
}
