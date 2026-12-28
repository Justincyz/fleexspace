package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.PdaBindToken;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.Optional;

/** PDA 绑定令牌仓储（OMP 签发、WMS 注册消费）。 */
public interface PdaBindTokenRepository extends JpaRepository<PdaBindToken, Long> {
    Optional<PdaBindToken> findByTenantIdAndTokenHash(Long tenantId, String tokenHash);

    /**
     * 深挖二十九轮：注册消费走行锁查询——并发同令牌注册串行化，
     * 后到者在锁内复查 consumedAt，恰一成功（此前双读未消费双双注册，双花）。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PdaBindToken e where e.tenantId = :tenantId and e.tokenHash = :tokenHash")
    Optional<PdaBindToken> findByTenantIdAndTokenHashLocked(@Param("tenantId") Long tenantId,
                                                            @Param("tokenHash") String tokenHash);

    /** 深挖三十八轮：撤销走行锁——与注册消费串行化，撤销/消费恰一先行。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PdaBindToken e where e.tenantId = :tenantId and e.id = :id")
    Optional<PdaBindToken> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId,
                                                     @Param("id") Long id);

    /**
     * 深挖三十八轮：OMP 列表按派生状态筛选（status=null 即 ACTIVE 口径：
     * 未消费、未撤销、未过期）；warehouseId 可空。
     */
    @Query("""
            select e from PdaBindToken e where e.tenantId = :tenantId
              and (:warehouseId is null or e.warehouseId = :warehouseId)
              and ((:status = 'ACTIVE' and e.consumedAt is null and e.revokedAt is null
                    and e.expiresAt > :now)
                or (:status = 'CONSUMED' and e.consumedAt is not null)
                or (:status = 'REVOKED' and e.revokedAt is not null)
                or (:status = 'EXPIRED' and e.consumedAt is null and e.revokedAt is null
                    and e.expiresAt <= :now))
            """)
    Page<PdaBindToken> pageByStatus(@Param("tenantId") Long tenantId,
                                    @Param("warehouseId") Long warehouseId,
                                    @Param("status") String status,
                                    @Param("now") Instant now,
                                    Pageable pageable);

    /**
     * 深挖四十一轮：过期件清理候选——终态（已消费/已撤销/已过期）且终态
     * 时刻早于 cutoff；活跃令牌（未消费未撤销未过期）永不入选。
     */
    @Query("""
            select e from PdaBindToken e where e.tenantId = :tenantId
              and ((e.consumedAt is not null and e.consumedAt < :cutoff)
                or (e.revokedAt is not null and e.revokedAt < :cutoff)
                or (e.consumedAt is null and e.revokedAt is null
                    and e.expiresAt < :cutoff))
            """)
    java.util.List<PdaBindToken> findCleanupCandidates(@Param("tenantId") Long tenantId,
                                                       @Param("cutoff") Instant cutoff);
}
