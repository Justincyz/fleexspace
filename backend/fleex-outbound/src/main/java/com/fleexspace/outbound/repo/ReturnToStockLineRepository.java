package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.ReturnToStockLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReturnToStockLineRepository extends JpaRepository<ReturnToStockLine, Long> {

    List<ReturnToStockLine> findByTenantIdAndReturnOrderId(Long tenantId, Long returnOrderId);
}
