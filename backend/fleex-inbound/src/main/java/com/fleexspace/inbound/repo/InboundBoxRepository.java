package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundBox;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface InboundBoxRepository extends JpaRepository<InboundBox, Long> {

    Optional<InboundBox> findByTenantIdAndId(Long tenantId, Long id);

    List<InboundBox> findByTenantIdAndInboundOrderId(Long tenantId, Long inboundOrderId);

    List<InboundBox> findByTenantIdAndBoxMarkNo(Long tenantId, String boxMarkNo);
}
