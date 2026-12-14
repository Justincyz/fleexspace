package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.OrderPoolLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderPoolLineRepository extends JpaRepository<OrderPoolLine, Long> {
    List<OrderPoolLine> findByTenantIdAndPoolEntryIdOrderByIdAsc(Long tenantId, Long poolEntryId);
}
