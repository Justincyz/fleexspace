package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.BoxType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BoxTypeRepository extends JpaRepository<BoxType, Long> {

    boolean existsByTenantIdAndCustomerIdAndBarcode(Long tenantId, Long customerId, String barcode);

    Optional<BoxType> findByTenantIdAndId(Long tenantId, Long id);

    List<BoxType> findByTenantIdAndCustomerId(Long tenantId, Long customerId);
}
