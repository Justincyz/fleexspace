package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.ExceptionParcel;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExceptionParcelRepository extends JpaRepository<ExceptionParcel, Long> {

    Optional<ExceptionParcel> findByTenantIdAndId(Long tenantId, Long id);

    List<ExceptionParcel> findByTenantIdAndWarehouseId(Long tenantId, Long warehouseId);

    List<ExceptionParcel> findByTenantIdAndWarehouseIdAndStatusIn(Long tenantId, Long warehouseId,
                                                                  List<ExceptionParcel.Status> statuses);
}
