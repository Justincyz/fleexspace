package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.WaveOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface WaveOrderRepository extends JpaRepository<WaveOrder, Long> {

    Optional<WaveOrder> findByTenantIdAndId(Long tenantId, Long id);
}
