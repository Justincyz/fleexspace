package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.RelabelWorkRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RelabelWorkRecordRepository extends JpaRepository<RelabelWorkRecord, Long> {

    Optional<RelabelWorkRecord> findByTenantIdAndId(Long tenantId, Long id);

    List<RelabelWorkRecord> findByTenantIdAndReturnOrderIdOrderByIdAsc(Long tenantId, Long returnOrderId);

    List<RelabelWorkRecord> findByTenantIdAndReturnLineIdAndStatusNot(Long tenantId, Long returnLineId,
                                                                        RelabelWorkRecord.Status status);

    List<RelabelWorkRecord> findByTenantIdAndWarehouseIdAndStatusOrderByIdAsc(Long tenantId, Long warehouseId,
                                                                                RelabelWorkRecord.Status status);

    List<RelabelWorkRecord> findByTenantIdAndWarehouseIdOrderByIdAsc(Long tenantId, Long warehouseId);

    List<RelabelWorkRecord> findByTenantIdAndCustomerIdOrderByIdDesc(Long tenantId, Long customerId);

    // WMS 首页队列计数（WP-10 盘点 #5）
    long countByTenantIdAndWarehouseIdAndStatusIn(Long tenantId, Long warehouseId,
            java.util.Collection<com.fleexspace.inbound.domain.RelabelWorkRecord.Status> statuses);
}
