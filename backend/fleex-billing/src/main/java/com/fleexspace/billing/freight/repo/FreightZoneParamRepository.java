package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightZoneParam;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FreightZoneParamRepository extends JpaRepository<FreightZoneParam, Long> {
    List<FreightZoneParam> findByTenantIdAndOwnerTypeAndOwnerId(
            Long tenantId, FreightBand.OwnerType ownerType, Long ownerId);
    Optional<FreightZoneParam> findByTenantIdAndOwnerTypeAndOwnerIdAndZoneCode(
            Long tenantId, FreightBand.OwnerType ownerType, Long ownerId, String zoneCode);
    void deleteByTenantIdAndOwnerTypeAndOwnerId(
            Long tenantId, FreightBand.OwnerType ownerType, Long ownerId);
}
