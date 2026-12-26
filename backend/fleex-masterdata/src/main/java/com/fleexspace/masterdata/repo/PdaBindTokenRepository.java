package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.PdaBindToken;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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
}
