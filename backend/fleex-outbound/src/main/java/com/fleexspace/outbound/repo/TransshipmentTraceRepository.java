package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.TransshipmentTrace;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TransshipmentTraceRepository extends JpaRepository<TransshipmentTrace, Long> {

    List<TransshipmentTrace> findByTenantIdAndTransshipmentOrderId(Long tenantId, Long transshipmentOrderId);
}
