package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.OutboundException;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OutboundExceptionRepository extends JpaRepository<OutboundException, Long> {

    Optional<OutboundException> findByTenantIdAndId(Long tenantId, Long id);

    List<OutboundException> findByTenantIdAndOutboundOrderId(Long tenantId, Long outboundOrderId);

    /** OMS 异常队列：客户名下全部可见异常（经出库单归属客户过滤在服务层完成）。 */
    List<OutboundException> findByTenantIdAndOmsVisibleTrue(Long tenantId);
}
