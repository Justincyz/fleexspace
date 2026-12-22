package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.FreightSurcharge;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface FreightSurchargeRepository extends JpaRepository<FreightSurcharge, Long> {
    Optional<FreightSurcharge> findByTenantIdAndId(Long tenantId, Long id);

    /** 按 id 编辑行锁串行化（§131 口径；Locked 命名纳入行锁刷新切面 §132）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from FreightSurcharge s where s.tenantId = :tenantId and s.id = :id")
    Optional<FreightSurcharge> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
    List<FreightSurcharge> findByTenantIdAndFreightIdOrderBySortOrderAsc(Long tenantId, Long freightId);
}
