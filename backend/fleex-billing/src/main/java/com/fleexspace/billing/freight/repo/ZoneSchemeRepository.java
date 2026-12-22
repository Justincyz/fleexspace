package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.ZoneScheme;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ZoneSchemeRepository extends JpaRepository<ZoneScheme, Long> {
    Optional<ZoneScheme> findByTenantIdAndId(Long tenantId, Long id);
    List<ZoneScheme> findByTenantIdOrderByIdAsc(Long tenantId);
}
