package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.SurchargeProvinceRate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SurchargeProvinceRateRepository extends JpaRepository<SurchargeProvinceRate, Long> {
    List<SurchargeProvinceRate> findByTenantIdAndSurchargeId(Long tenantId, Long surchargeId);
    void deleteByTenantIdAndSurchargeId(Long tenantId, Long surchargeId);
}
