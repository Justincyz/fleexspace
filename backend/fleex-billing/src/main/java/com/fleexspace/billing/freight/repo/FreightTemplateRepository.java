package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.FreightTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FreightTemplateRepository extends JpaRepository<FreightTemplate, Long> {
    Optional<FreightTemplate> findByTenantIdAndId(Long tenantId, Long id);
    List<FreightTemplate> findByTenantIdOrderByIdAsc(Long tenantId);
}
