package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.FeeItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FeeItemRepository extends JpaRepository<FeeItem, Long> {

    Optional<FeeItem> findByTenantIdAndId(Long tenantId, Long id);

    List<FeeItem> findByTenantId(Long tenantId);
}
