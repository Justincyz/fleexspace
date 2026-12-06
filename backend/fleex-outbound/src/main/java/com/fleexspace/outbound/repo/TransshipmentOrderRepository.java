package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.TransshipmentOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TransshipmentOrderRepository extends JpaRepository<TransshipmentOrder, Long> {

    Optional<TransshipmentOrder> findByTenantIdAndId(Long tenantId, Long id);
}
