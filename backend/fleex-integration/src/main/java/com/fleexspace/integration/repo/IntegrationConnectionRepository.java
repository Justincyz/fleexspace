package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.IntegrationConnection;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface IntegrationConnectionRepository extends JpaRepository<IntegrationConnection, Long> {
    Optional<IntegrationConnection> findByTenantIdAndId(Long tenantId, Long id);

    /** 深挖二十九轮：连接变更面行锁串行化（双开通双签凭证/轮换×停用/设置覆盖竞态）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from IntegrationConnection e where e.tenantId = :tenantId and e.id = :id")
    Optional<IntegrationConnection> findByTenantIdAndIdLocked(
            @Param("tenantId") Long tenantId, @Param("id") Long id);
    Optional<IntegrationConnection> findByAppKey(String appKey);
    List<IntegrationConnection> findByTenantIdOrderByIdDesc(Long tenantId);
    /** 深挖六十四轮：领星同步按来源系统定位连接（多客户时逐连接同步接续）。 */
    List<IntegrationConnection> findByTenantIdAndSourceSystemCodeOrderByIdAsc(
            Long tenantId, String sourceSystemCode);
    boolean existsByTenantIdAndCustomerIdAndSourceSystemCodeAndEnvironment(Long tenantId, Long customerId,
            String sourceSystemCode, com.fleexspace.integration.canonical.IntegrationCanonical.Environment environment);
}
