package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.OrderPoolEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OrderPoolEntryRepository extends JpaRepository<OrderPoolEntry, Long> {
    Optional<OrderPoolEntry> findByTenantIdAndId(Long tenantId, Long id);
    Optional<OrderPoolEntry> findByTenantIdAndConnectionIdAndExternalOrderNo(
            Long tenantId, Long connectionId, String externalOrderNo);
    Optional<OrderPoolEntry> findByTenantIdAndCustomerIdAndBusinessIdentityKey(
            Long tenantId, Long customerId, String businessIdentityKey);
    List<OrderPoolEntry> findByTenantIdOrderByIdDesc(Long tenantId);
    List<OrderPoolEntry> findByTenantIdAndStatusOrderByIdDesc(Long tenantId, OrderPoolEntry.Status status);
    List<OrderPoolEntry> findByTenantIdAndStatusIn(Long tenantId, List<OrderPoolEntry.Status> statuses);
    Optional<OrderPoolEntry> findByTenantIdAndOutboundOrderId(Long tenantId, Long outboundOrderId);
}
