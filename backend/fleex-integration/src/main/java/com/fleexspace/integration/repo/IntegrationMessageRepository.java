package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.IntegrationMessage;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface IntegrationMessageRepository extends JpaRepository<IntegrationMessage, Long> {
    Optional<IntegrationMessage> findByTenantIdAndId(Long tenantId, Long id);
    Optional<IntegrationMessage> findByTenantIdAndDedupKey(Long tenantId, String dedupKey);
    List<IntegrationMessage> findByTenantIdOrderByIdDesc(Long tenantId);
    List<IntegrationMessage> findByTenantIdAndDirectionAndStatusAndNextRetryAtLessThanEqualOrderByIdAsc(
            Long tenantId, IntegrationMessage.Direction direction, IntegrationMessage.Status status, Instant due);
    List<IntegrationMessage> findByTenantIdAndDirectionAndStatusOrderByIdAsc(
            Long tenantId, IntegrationMessage.Direction direction, IntegrationMessage.Status status);

    /** 深挖二十五轮：到期冲刷按类型过滤 + 分页上限（此前全量拉回内存再过滤、无上限）。 */
    List<IntegrationMessage> findByTenantIdAndDirectionAndStatusAndMessageTypeAndNextRetryAtLessThanEqualOrderByIdAsc(
            Long tenantId, IntegrationMessage.Direction direction, IntegrationMessage.Status status,
            String messageType, Instant due, Pageable pageable);

    /**
     * 深挖二十五轮 lease-CAS 认领：next_retry_at 前推为租约到期时刻，单行条件
     * UPDATE 原子认领——并发认领输家在行锁后重估谓词（next_retry_at 已前推
     * 到未来）更新 0 行。返回 1=认领成功，0=已被认领/已终态/未到期。
     * REQUIRES_NEW 独立提交（afterCommit 调用面旧事务资源尚绑定、
     * REQUIRED 会误 join 无事务同步；认领须先于平台调用落库）。无 SENDING 态（CHECK 约束需迁移，登记）：PENDING+未来时刻兼表退避与
     * 认领中，运营视图不可区分，迁移窗口补 SENDING+认领字段。
     */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.nextRetryAt = :leaseUntil, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId "
            + "and m.direction = :direction and m.messageType = :messageType "
            + "and m.status = :pending "
            + "and (m.nextRetryAt is null or m.nextRetryAt <= :now)")
    int claimLease(@Param("id") Long id, @Param("tenantId") Long tenantId,
                   @Param("direction") IntegrationMessage.Direction direction,
                   @Param("messageType") String messageType,
                   @Param("pending") IntegrationMessage.Status pending,
                   @Param("now") Instant now, @Param("leaseUntil") Instant leaseUntil,
                   @Param("operator") String operator);

    /**
     * 深挖二十五轮围栏回写（成功）：仅当仍 PENDING 且 attempts/租约时刻与认领
     * 快照一致才落 SENT；返回 0=租约过期被接管或期间被 abandon/replay 改动，
     * 调用方不得覆盖。attempts 回写时才自增（认领不烧次数、崩溃不吃配额）。
     */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.status = :sent, m.sentAt = :now, "
            + "m.attempts = m.attempts + 1, m.lastError = null, "
            + "m.outcome = 'PLATFORM_CONFIRMED', m.nextRetryAt = null, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId and m.status = :pending "
            + "and m.attempts = :snapshotAttempts and m.nextRetryAt = :leaseUntil")
    int completeSentFenced(@Param("id") Long id, @Param("tenantId") Long tenantId,
                           @Param("pending") IntegrationMessage.Status pending,
                           @Param("sent") IntegrationMessage.Status sent,
                           @Param("snapshotAttempts") int snapshotAttempts,
                           @Param("leaseUntil") Instant leaseUntil,
                           @Param("now") Instant now, @Param("operator") String operator);

    /** 深挖二十五轮围栏回写（失败退避）：围栏同 completeSentFenced。 */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.nextRetryAt = :nextRetryAt, "
            + "m.attempts = m.attempts + 1, m.lastError = :lastError, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId and m.status = :pending "
            + "and m.attempts = :snapshotAttempts and m.nextRetryAt = :leaseUntil")
    int rescheduleRetryFenced(@Param("id") Long id, @Param("tenantId") Long tenantId,
                              @Param("pending") IntegrationMessage.Status pending,
                              @Param("snapshotAttempts") int snapshotAttempts,
                              @Param("leaseUntil") Instant leaseUntil,
                              @Param("nextRetryAt") Instant nextRetryAt,
                              @Param("lastError") String lastError,
                              @Param("now") Instant now, @Param("operator") String operator);

    /** 深挖二十五轮围栏回写（死信）：返回 1 才落死信异常，防双落。 */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.status = :dead, m.nextRetryAt = null, "
            + "m.attempts = m.attempts + 1, m.lastError = :lastError, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId and m.status = :pending "
            + "and m.attempts = :snapshotAttempts and m.nextRetryAt = :leaseUntil")
    int markDeadFenced(@Param("id") Long id, @Param("tenantId") Long tenantId,
                       @Param("pending") IntegrationMessage.Status pending,
                       @Param("dead") IntegrationMessage.Status dead,
                       @Param("snapshotAttempts") int snapshotAttempts,
                       @Param("leaseUntil") Instant leaseUntil,
                       @Param("lastError") String lastError,
                       @Param("now") Instant now, @Param("operator") String operator);
}
