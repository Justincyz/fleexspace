package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface InboundLineRepository extends JpaRepository<InboundLine, Long> {

    Optional<InboundLine> findByTenantIdAndId(Long tenantId, Long id);

    List<InboundLine> findByTenantIdAndInboundOrderId(Long tenantId, Long inboundOrderId);
}
