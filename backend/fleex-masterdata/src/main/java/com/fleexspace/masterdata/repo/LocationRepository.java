package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Location;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface LocationRepository extends JpaRepository<Location, Long> {
    Optional<Location> findByTenantIdAndId(Long tenantId, Long id);
    Optional<Location> findByTenantIdAndZoneIdAndCode(Long tenantId, Long zoneId, String code);
    boolean existsByTenantIdAndZoneIdAndCode(Long tenantId, Long zoneId, String code);
    List<Location> findByTenantIdAndZoneId(Long tenantId, Long zoneId);

    /** 库区下库位数（删区前校验，D-102-01） */
    long countByTenantIdAndZoneId(Long tenantId, Long zoneId);

    // 首页汇总计数（WP-10 盘点 #4）
    long countByTenantId(Long tenantId);
    long countByTenantIdAndEnabledTrue(Long tenantId);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Location e where e.tenantId = :tenantId and e.id = :id")
    Optional<Location> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
