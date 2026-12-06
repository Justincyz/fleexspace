package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.InventoryLock;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface InventoryLockRepository extends JpaRepository<InventoryLock, Long> {

    List<InventoryLock> findByTenantIdAndDocNo(Long tenantId, String docNo);

    List<InventoryLock> findByTenantIdAndDocNoAndStatus(Long tenantId, String docNo, InventoryLock.Status status);
}
