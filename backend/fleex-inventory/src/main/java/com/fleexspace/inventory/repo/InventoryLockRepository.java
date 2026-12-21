package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.InventoryLock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface InventoryLockRepository extends JpaRepository<InventoryLock, Long> {

    List<InventoryLock> findByTenantIdAndDocNo(Long tenantId, String docNo);

    List<InventoryLock> findByTenantIdAndDocNoAndStatus(Long tenantId, String docNo, InventoryLock.Status status);

    /** 深挖十轮：释放/扣减经行锁取 ACTIVE 明细——并发释放 vs 扣减/双释放同临界区，
     *  后到者锁等待后按 READ COMMITTED 重检状态，只见仍 ACTIVE 者。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from InventoryLock l where l.tenantId = :tenantId and l.docNo = :docNo"
            + " and l.status = :status order by l.id asc")
    List<InventoryLock> findByTenantIdAndDocNoAndStatusLocked(@Param("tenantId") Long tenantId,
                                                              @Param("docNo") String docNo,
                                                              @Param("status") InventoryLock.Status status);
}
