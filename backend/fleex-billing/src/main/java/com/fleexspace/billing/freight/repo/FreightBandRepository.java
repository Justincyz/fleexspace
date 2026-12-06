package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.FreightBand;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FreightBandRepository extends JpaRepository<FreightBand, Long> {
    List<FreightBand> findByTenantIdAndOwnerTypeAndOwnerId(Long tenantId, FreightBand.OwnerType ownerType, Long ownerId);
    long countByTenantIdAndOwnerTypeAndOwnerId(Long tenantId, FreightBand.OwnerType ownerType, Long ownerId);
    List<FreightBand> findByTenantIdAndOwnerTypeAndOwnerIdAndZoneCodeOrderByEndWeightAsc(
            Long tenantId, FreightBand.OwnerType ownerType, Long ownerId, String zoneCode);
    void deleteByTenantIdAndOwnerTypeAndOwnerId(Long tenantId, FreightBand.OwnerType ownerType, Long ownerId);
    void deleteByTenantIdAndOwnerTypeAndOwnerIdAndZoneCode(
            Long tenantId, FreightBand.OwnerType ownerType, Long ownerId, String zoneCode);
}
