package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.ForecastPoolEntry;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ForecastPoolEntryRepository extends JpaRepository<ForecastPoolEntry, Long> {
    Optional<ForecastPoolEntry> findByTenantIdAndId(Long tenantId, Long id);

    /** 放行/拒绝/取消行锁串行化（池放行事务边界重构，承接 §131 登记）：锁覆盖全程。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from ForecastPoolEntry e where e.tenantId = :tenantId and e.id = :id")
    Optional<ForecastPoolEntry> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
    Optional<ForecastPoolEntry> findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
            Long tenantId, Long connectionId, ForecastPoolEntry.ForecastType forecastType,
            String externalForecastNo);
    Optional<ForecastPoolEntry> findByTenantIdAndCustomerIdAndForecastTypeAndBusinessIdentityKey(
            Long tenantId, Long customerId, ForecastPoolEntry.ForecastType forecastType,
            String businessIdentityKey);
    List<ForecastPoolEntry> findByTenantIdOrderByIdDesc(Long tenantId);
    List<ForecastPoolEntry> findByTenantIdAndStatusOrderByIdDesc(
            Long tenantId, ForecastPoolEntry.Status status);
    List<ForecastPoolEntry> findByTenantIdAndForecastTypeOrderByIdDesc(
            Long tenantId, ForecastPoolEntry.ForecastType forecastType);
    List<ForecastPoolEntry> findByTenantIdAndStatusAndForecastTypeOrderByIdDesc(
            Long tenantId, ForecastPoolEntry.Status status,
            ForecastPoolEntry.ForecastType forecastType);
}
