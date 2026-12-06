package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.WavePickLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WavePickLineRepository extends JpaRepository<WavePickLine, Long> {

    List<WavePickLine> findByTenantIdAndWaveIdAndViewType(Long tenantId, Long waveId, WavePickLine.ViewType viewType);

    List<WavePickLine> findByTenantIdAndWaveIdAndOutboundOrderId(Long tenantId, Long waveId, Long outboundOrderId);

    void deleteByTenantIdAndWaveIdAndOutboundOrderId(Long tenantId, Long waveId, Long outboundOrderId);
}
