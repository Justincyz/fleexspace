package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.SurchargeWindow;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SurchargeWindowRepository extends JpaRepository<SurchargeWindow, Long> {
    List<SurchargeWindow> findByTenantIdAndSurchargeId(Long tenantId, Long surchargeId);
    void deleteByTenantIdAndSurchargeId(Long tenantId, Long surchargeId);
}
