package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.TransferOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TransferOrderRepository extends JpaRepository<TransferOrder, Long> {

    Optional<TransferOrder> findByTenantIdAndId(Long tenantId, Long id);
}
