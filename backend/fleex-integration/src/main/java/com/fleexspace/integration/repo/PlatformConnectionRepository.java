package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.PlatformConnection;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface PlatformConnectionRepository extends JpaRepository<PlatformConnection, Long> {
    java.util.Optional<PlatformConnection> findByTenantIdAndId(Long tenantId, Long id);
    java.util.List<PlatformConnection> findByTenantIdOrderByIdDesc(Long tenantId);
    java.util.List<PlatformConnection> findByTenantIdAndStatus(Long tenantId, PlatformConnection.Status status);
    java.util.Optional<PlatformConnection> findByPlatformCodeAndShopCode(String platformCode, String shopCode);
    boolean existsByTenantIdAndCustomerIdAndPlatformCodeAndShopCode(Long tenantId, Long customerId, String platformCode, String shopCode);

    boolean existsByTenantIdAndPlatformCodeAndShopCode(Long tenantId, String platformCode, String shopCode);
    java.util.Optional<PlatformConnection> findByTenantIdAndIntegrationConnectionId(Long tenantId, Long integrationConnectionId);

    /** 深挖二十三轮：连接变更面行锁串行化（双刷新/解绑×刷新/同 code 双放竞态）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PlatformConnection e where e.tenantId = :tenantId and e.id = :id")
    java.util.Optional<PlatformConnection> findByTenantIdAndIdLocked(
            @Param("tenantId") Long tenantId, @Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PlatformConnection e where e.platformCode = :platformCode "
            + "and e.shopCode = :shopCode")
    java.util.Optional<PlatformConnection> findByPlatformCodeAndShopCodeLocked(
            @Param("platformCode") String platformCode, @Param("shopCode") String shopCode);

    /** 水位单调推进单字段更新：不全实体 merge 覆盖期间的令牌/设置变更。
     * 调用面（PlatformSyncService）非事务方法，@Modifying 须自带事务
     * （此前 save() 靠仓储事务，单字段更新同口径）。 */
    @Transactional
    @Modifying
    @Query("update PlatformConnection e set e.orderWatermark = :watermark, e.updatedBy = :operator "
            + "where e.id = :id and (e.orderWatermark is null or e.orderWatermark < :watermark)")
    int advanceWatermark(@Param("id") Long id, @Param("watermark") Instant watermark,
                         @Param("operator") String operator);

    @Transactional
    @Modifying
    @Query("update PlatformConnection e set e.lastInventorySyncAt = :at, e.updatedBy = :operator "
            + "where e.id = :id")
    int touchInventorySync(@Param("id") Long id, @Param("at") Instant at,
                           @Param("operator") String operator);
}
