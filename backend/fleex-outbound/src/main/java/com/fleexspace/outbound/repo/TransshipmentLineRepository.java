package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.TransshipmentLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TransshipmentLineRepository extends JpaRepository<TransshipmentLine, Long> {

    List<TransshipmentLine> findByTenantIdAndTransshipmentOrderId(Long tenantId, Long transshipmentOrderId);

    Optional<TransshipmentLine> findByTenantIdAndId(Long tenantId, Long id);
}
