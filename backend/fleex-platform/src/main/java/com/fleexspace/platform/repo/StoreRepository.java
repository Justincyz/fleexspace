package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.Store;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface StoreRepository extends JpaRepository<Store, Long> {

    Optional<Store> findByTenantIdAndId(Long tenantId, Long id);

    List<Store> findByTenantIdAndCustomerId(Long tenantId, Long customerId);
}
