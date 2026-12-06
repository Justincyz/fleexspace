package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.BillingSettings;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BillingSettingsRepository extends JpaRepository<BillingSettings, Long> {

    Optional<BillingSettings> findByTenantIdAndId(Long tenantId, Long id);

    List<BillingSettings> findByTenantId(Long tenantId);
}
