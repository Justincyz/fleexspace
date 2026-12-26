package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.FeeItem;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface FeeItemRepository extends JpaRepository<FeeItem, Long> {

    Optional<FeeItem> findByTenantIdAndId(Long tenantId, Long id);

    /** 深挖二十九轮：规则整表替换先锁费用项父行串行化（Locked 命名纳入行锁刷新切面）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from FeeItem e where e.tenantId = :tenantId and e.id = :id")
    Optional<FeeItem> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);

    List<FeeItem> findByTenantId(Long tenantId);
}
