package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.PutawayLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PutawayLineRepository extends JpaRepository<PutawayLine, Long> {

    Optional<PutawayLine> findByTenantIdAndId(Long tenantId, Long id);

    List<PutawayLine> findByTenantIdAndPutawayOrderId(Long tenantId, Long putawayOrderId);
}
