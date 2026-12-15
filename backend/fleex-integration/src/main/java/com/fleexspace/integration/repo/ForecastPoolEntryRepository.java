package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.ForecastPoolEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ForecastPoolEntryRepository extends JpaRepository<ForecastPoolEntry, Long> {
    Optional<ForecastPoolEntry> findByTenantIdAndId(Long tenantId, Long id);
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
