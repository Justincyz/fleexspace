package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface IntegrationExceptionRepository extends JpaRepository<IntegrationExceptionRecord, Long> {
    Optional<IntegrationExceptionRecord> findByTenantIdAndId(Long tenantId, Long id);
    List<IntegrationExceptionRecord> findByTenantIdAndStatusOrderByIdDesc(
            Long tenantId, IntegrationExceptionRecord.Status status);
    List<IntegrationExceptionRecord> findByTenantIdOrderByIdDesc(Long tenantId);
    List<IntegrationExceptionRecord> findByTenantIdAndPoolEntryIdAndStatus(
            Long tenantId, Long poolEntryId, IntegrationExceptionRecord.Status status);
    List<IntegrationExceptionRecord> findByTenantIdAndForecastPoolEntryIdAndStatus(
            Long tenantId, Long forecastPoolEntryId, IntegrationExceptionRecord.Status status);
    /** 同因去重候选（深挖六轮）：同连接同类型 OPEN 行，服务层再按落点+原因精确比对。 */
    List<IntegrationExceptionRecord> findByTenantIdAndConnectionIdAndTypeAndStatus(
            Long tenantId, Long connectionId, IntegrationExceptionRecord.Type type,
            IntegrationExceptionRecord.Status status);
}
