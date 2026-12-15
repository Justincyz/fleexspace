package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.CarrierZoneRule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CarrierZoneRuleRepository extends JpaRepository<CarrierZoneRule, Long> {

    List<CarrierZoneRule> findByTenantIdAndWarehouseIdAndCarrierCodeOrderByZipFromAsc(
            Long tenantId, Long warehouseId, String carrierCode);

    List<CarrierZoneRule> findByTenantIdAndCarrierCode(Long tenantId, String carrierCode);

    Optional<CarrierZoneRule> findByTenantIdAndWarehouseIdAndCarrierCodeAndZipFromAndZipTo(
            Long tenantId, Long warehouseId, String carrierCode, String zipFrom, String zipTo);

    void deleteByTenantIdAndWarehouseIdAndCarrierCode(Long tenantId, Long warehouseId, String carrierCode);
}
