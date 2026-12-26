package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.WorkTicket;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface WorkTicketRepository extends JpaRepository<WorkTicket, Long> {

    Optional<WorkTicket> findByTenantIdAndId(Long tenantId, Long id);

    /** 状态流转行锁串行化（深挖 §131 口径）：并发回复/流转不丢更新。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from WorkTicket t where t.tenantId = :tenantId and t.id = :id")
    Optional<WorkTicket> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId,
                                                   @Param("id") Long id);

    @Query("select t from WorkTicket t where t.tenantId = :tenantId"
            + " and (:status is null or t.status = :status)"
            + " and (:customerId is null or t.customerId = :customerId)"
            + " and (:warehouseId is null or t.warehouseId = :warehouseId)"
            + " and (:pattern is null or lower(t.docNo) like :pattern escape '\\'"
            + "      or lower(t.title) like :pattern escape '\\'"
            + "      or lower(coalesce(t.relatedDocNo, '')) like :pattern escape '\\')"
            + " order by t.id desc")
    Page<WorkTicket> pageTickets(@Param("tenantId") Long tenantId,
                                 @Param("status") WorkTicket.Status status,
                                 @Param("customerId") Long customerId,
                                 @Param("warehouseId") Long warehouseId,
                                 @Param("pattern") String pattern,
                                 Pageable pageable);
}
