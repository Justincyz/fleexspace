package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.OutboundLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OutboundLineRepository extends JpaRepository<OutboundLine, Long> {

    List<OutboundLine> findByTenantIdAndOutboundOrderId(Long tenantId, Long outboundOrderId);

    Optional<OutboundLine> findByTenantIdAndOutboundOrderIdAndProductId(Long tenantId, Long outboundOrderId,
                                                                         Long productId);
}
