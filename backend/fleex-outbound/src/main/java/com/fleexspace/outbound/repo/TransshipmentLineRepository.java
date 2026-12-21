package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.TransshipmentLine;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface TransshipmentLineRepository extends JpaRepository<TransshipmentLine, Long> {

    List<TransshipmentLine> findByTenantIdAndTransshipmentOrderId(Long tenantId, Long transshipmentOrderId);

    Optional<TransshipmentLine> findByTenantIdAndId(Long tenantId, Long id);

    /** 深挖十轮：转运收货/出库行锁串行化（并发双收/双出不得超量）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from TransshipmentLine e where e.tenantId = :tenantId and e.id = :id")
    Optional<TransshipmentLine> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
