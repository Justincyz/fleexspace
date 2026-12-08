package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.WaveOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WaveOrderRepository extends JpaRepository<WaveOrder, Long> {

    Optional<WaveOrder> findByTenantIdAndId(Long tenantId, Long id);

    /** 列表视图批量回填波次代码用（一次查回整页订单所属波次，避免逐单 N+1）。 */
    List<WaveOrder> findByTenantIdAndIdIn(Long tenantId, Collection<Long> ids);
}
