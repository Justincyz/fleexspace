package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.ReturnLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ReturnLineRepository extends JpaRepository<ReturnLine, Long> {

    Optional<ReturnLine> findByTenantIdAndId(Long tenantId, Long id);

    List<ReturnLine> findByTenantIdAndReturnOrderId(Long tenantId, Long returnOrderId);
}
