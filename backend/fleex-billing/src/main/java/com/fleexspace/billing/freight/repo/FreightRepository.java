package com.fleexspace.billing.freight.repo;

import com.fleexspace.billing.freight.domain.Freight;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface FreightRepository extends JpaRepository<Freight, Long> {
    Optional<Freight> findByTenantIdAndId(Long tenantId, Long id);

    /** 深挖二十九轮：整表替换/check-then-act 先锁父行串行化（Locked 命名纳入行锁刷新切面）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Freight e where e.tenantId = :tenantId and e.id = :id")
    Optional<Freight> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
    List<Freight> findByTenantIdAndChannelCode(Long tenantId, String channelCode);
    List<Freight> findByTenantIdOrderByIdAsc(Long tenantId);
}
