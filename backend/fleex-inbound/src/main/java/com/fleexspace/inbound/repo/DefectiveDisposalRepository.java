package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.DefectiveDisposal;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DefectiveDisposalRepository extends JpaRepository<DefectiveDisposal, Long> {

    Optional<DefectiveDisposal> findByTenantIdAndId(Long tenantId, Long id);

    List<DefectiveDisposal> findByTenantIdAndInventoryIdAndStatus(Long tenantId, Long inventoryId,
                                                                   DefectiveDisposal.Status status);

    List<DefectiveDisposal> findByTenantIdAndWarehouseIdOrderByIdDesc(Long tenantId, Long warehouseId);

    List<DefectiveDisposal> findByTenantIdAndWarehouseIdAndStatusOrderByIdDesc(
            Long tenantId, Long warehouseId, DefectiveDisposal.Status status);
}
