package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.RelabelWorkRecord;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface RelabelWorkRecordRepository extends JpaRepository<RelabelWorkRecord, Long> {

    Optional<RelabelWorkRecord> findByTenantIdAndId(Long tenantId, Long id);

    List<RelabelWorkRecord> findByTenantIdAndReturnOrderIdOrderByIdAsc(Long tenantId, Long returnOrderId);

    List<RelabelWorkRecord> findByTenantIdAndReturnLineId(Long tenantId, Long returnLineId);

    List<RelabelWorkRecord> findByTenantIdAndReturnLineIdAndStatusNot(Long tenantId, Long returnLineId,
                                                                        RelabelWorkRecord.Status status);

    List<RelabelWorkRecord> findByTenantIdAndWarehouseIdAndStatusOrderByIdAsc(Long tenantId, Long warehouseId,
                                                                                RelabelWorkRecord.Status status);

    List<RelabelWorkRecord> findByTenantIdAndWarehouseIdOrderByIdAsc(Long tenantId, Long warehouseId);

    List<RelabelWorkRecord> findByTenantIdAndCustomerIdOrderByIdDesc(Long tenantId, Long customerId);

    // WMS 首页队列计数（WP-10 盘点 #5）
    long countByTenantIdAndWarehouseIdAndStatusIn(Long tenantId, Long warehouseId,
            java.util.Collection<com.fleexspace.inbound.domain.RelabelWorkRecord.Status> statuses);

    /** 深挖十轮：换标作业状态推进/完成行锁串行化（计费触发量不双记）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from RelabelWorkRecord e where e.tenantId = :tenantId and e.id = :id")
    Optional<RelabelWorkRecord> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
