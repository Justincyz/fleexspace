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

    /** 深挖三十一轮：按类型查 PENDING（库存防抖合并只扫本类型，不全量拉回过滤）。 */
    List<IntegrationMessage> findByTenantIdAndDirectionAndStatusAndMessageTypeOrderByIdAsc(
            Long tenantId, IntegrationMessage.Direction direction, IntegrationMessage.Status status,
            String messageType);

    /** 深挖三十一轮：行锁读（replay/abandon 与认领回写串行化，Locked 结尾纳入 refresh 切面）。 */
    @org.springframework.data.jpa.repository.Lock(
            jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from IntegrationMessage m where m.tenantId = :tenantId and m.id = :id")
    Optional<IntegrationMessage> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId,
                                                           @Param("id") Long id);

    /**
     * 深挖二十五轮 lease-CAS 认领，深挖三十二轮 SENDING 化：认领即置
     * SENDING + claimed_by/claimed_at/lease_until（next_retry_at 同步
     * 前推为租约到期，兼容到期扫描口径），单行条件 UPDATE 原子认领——
     * 并发认领输家在行锁后重估谓词更新 0 行。可认领面：PENDING 且到期，
     * 或 SENDING 且租约已过期（持有者崩溃接管）。返回 1=认领成功，
     * 0=已被认领/已终态/未到期。REQUIRES_NEW 独立提交（认领须先于
     * 平台调用落库）。此前无 SENDING 态（§148 登记）：PENDING+未来
     * 时刻兼表退避与认领中、LEASE_CLAIMED 标记区分；现状态本身可区分，
     * outcome 不再写认领标记（存量标记行迁移回填 SENDING）。
     */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.status = :sending, "
            + "m.nextRetryAt = :leaseUntil, m.leaseUntil = :leaseUntil, "
            + "m.claimedBy = :operator, m.claimedAt = :now, m.outcome = null, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId "
            + "and m.direction = :direction and m.messageType = :messageType "
            + "and ((m.status = :pending "
            + "and (m.nextRetryAt is null or m.nextRetryAt <= :now)) "
            + "or (m.status = :sending and m.leaseUntil is not null "
            + "and m.leaseUntil <= :now))")
    int claimLease(@Param("id") Long id, @Param("tenantId") Long tenantId,
                   @Param("direction") IntegrationMessage.Direction direction,
                   @Param("messageType") String messageType,
                   @Param("pending") IntegrationMessage.Status pending,
                   @Param("sending") IntegrationMessage.Status sending,
                   @Param("now") Instant now, @Param("leaseUntil") Instant leaseUntil,
                   @Param("operator") String operator);

    /**
     * 深挖二十五轮围栏回写（成功），三十二轮 SENDING 围栏：仅当仍
     * SENDING 且 attempts/租约时刻与认领快照一致才落 SENT 并清认领
     * 字段；返回 0=租约过期被接管或期间被 abandon/replay 改动，
     * 调用方不得覆盖。attempts 回写时才自增（认领不烧次数）。
     */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.status = :sent, m.sentAt = :now, "
            + "m.attempts = m.attempts + 1, m.lastError = null, "
            + "m.outcome = 'PLATFORM_CONFIRMED', m.nextRetryAt = null, "
            + "m.claimedBy = null, m.claimedAt = null, m.leaseUntil = null, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId and m.status = :sending "
            + "and m.attempts = :snapshotAttempts and m.leaseUntil = :leaseUntil")
    int completeSentFenced(@Param("id") Long id, @Param("tenantId") Long tenantId,
                           @Param("sending") IntegrationMessage.Status sending,
                           @Param("sent") IntegrationMessage.Status sent,
                           @Param("snapshotAttempts") int snapshotAttempts,
                           @Param("leaseUntil") Instant leaseUntil,
                           @Param("now") Instant now, @Param("operator") String operator);

    /** 深挖二十五轮围栏回写（失败退避回 PENDING，清认领字段）：围栏同上。 */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.status = :pending, "
            + "m.nextRetryAt = :nextRetryAt, m.outcome = null, "
            + "m.claimedBy = null, m.claimedAt = null, m.leaseUntil = null, "
            + "m.attempts = m.attempts + 1, m.lastError = :lastError, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId and m.status = :sending "
            + "and m.attempts = :snapshotAttempts and m.leaseUntil = :leaseUntil")
    int rescheduleRetryFenced(@Param("id") Long id, @Param("tenantId") Long tenantId,
                              @Param("sending") IntegrationMessage.Status sending,
                              @Param("pending") IntegrationMessage.Status pending,
                              @Param("snapshotAttempts") int snapshotAttempts,
                              @Param("leaseUntil") Instant leaseUntil,
                              @Param("nextRetryAt") Instant nextRetryAt,
                              @Param("lastError") String lastError,
                              @Param("now") Instant now, @Param("operator") String operator);

    /** 深挖二十五轮围栏回写（死信，清认领字段）：返回 1 才落死信异常，防双落。 */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.status = :dead, m.nextRetryAt = null, "
            + "m.outcome = null, m.claimedBy = null, m.claimedAt = null, "
            + "m.leaseUntil = null, "
            + "m.attempts = m.attempts + 1, m.lastError = :lastError, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId and m.status = :sending "
            + "and m.attempts = :snapshotAttempts and m.leaseUntil = :leaseUntil")
    int markDeadFenced(@Param("id") Long id, @Param("tenantId") Long tenantId,
                       @Param("sending") IntegrationMessage.Status sending,
                       @Param("dead") IntegrationMessage.Status dead,
                       @Param("snapshotAttempts") int snapshotAttempts,
                       @Param("leaseUntil") Instant leaseUntil,
                       @Param("lastError") String lastError,
                       @Param("now") Instant now, @Param("operator") String operator);

    /**
     * 深挖三十一轮 outbox 通用认领，三十二轮 SENDING 化：不限
     * messageType，PENDING/WAITING_ENDPOINT 到期或 SENDING 租约过期
     * 均可认领，认领置 SENDING + 认领字段。返回 1=认领成功，
     * 0=已被认领/终态/未到期。
     */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.status = :sending, "
            + "m.nextRetryAt = :leaseUntil, m.leaseUntil = :leaseUntil, "
            + "m.claimedBy = :operator, m.claimedAt = :now, m.outcome = null, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId "
            + "and m.direction = :direction "
            + "and ((m.status in (:pending, :waiting) "
            + "and (m.nextRetryAt is null or m.nextRetryAt <= :now)) "
            + "or (m.status = :sending and m.leaseUntil is not null "
            + "and m.leaseUntil <= :now))")
    int claimLeaseForDispatch(@Param("id") Long id, @Param("tenantId") Long tenantId,
                              @Param("direction") IntegrationMessage.Direction direction,
                              @Param("pending") IntegrationMessage.Status pending,
                              @Param("waiting") IntegrationMessage.Status waiting,
                              @Param("sending") IntegrationMessage.Status sending,
                              @Param("now") Instant now, @Param("leaseUntil") Instant leaseUntil,
                              @Param("operator") String operator);

    /** 深挖三十一轮围栏回写（成功，outcome 参数化；三十二轮 SENDING 围栏）。 */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.status = :sent, m.sentAt = :now, "
            + "m.attempts = m.attempts + 1, m.lastError = null, "
            + "m.outcome = :outcome, m.nextRetryAt = null, "
            + "m.claimedBy = null, m.claimedAt = null, m.leaseUntil = null, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId and m.status = :sending "
            + "and m.attempts = :snapshotAttempts and m.leaseUntil = :leaseUntil")
    int completeSentFencedOutcome(@Param("id") Long id, @Param("tenantId") Long tenantId,
                                  @Param("sending") IntegrationMessage.Status sending,
                                  @Param("sent") IntegrationMessage.Status sent,
                                  @Param("snapshotAttempts") int snapshotAttempts,
                                  @Param("leaseUntil") Instant leaseUntil,
                                  @Param("outcome") String outcome,
                                  @Param("now") Instant now, @Param("operator") String operator);

    /** 深挖三十一轮围栏回写（端点未配置转 WAITING_ENDPOINT，不烧 attempts，清认领）。 */
    @Modifying
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    @Query("update IntegrationMessage m set m.status = :waiting, "
            + "m.nextRetryAt = null, m.outcome = null, m.lastError = :lastError, "
            + "m.claimedBy = null, m.claimedAt = null, m.leaseUntil = null, "
            + "m.updatedBy = :operator, m.updatedAt = :now "
            + "where m.id = :id and m.tenantId = :tenantId and m.status = :sending "
            + "and m.attempts = :snapshotAttempts and m.leaseUntil = :leaseUntil")
    int markWaitingFenced(@Param("id") Long id, @Param("tenantId") Long tenantId,
                          @Param("sending") IntegrationMessage.Status sending,
                          @Param("waiting") IntegrationMessage.Status waiting,
                          @Param("snapshotAttempts") int snapshotAttempts,
                          @Param("leaseUntil") Instant leaseUntil,
                          @Param("lastError") String lastError,
                          @Param("now") Instant now, @Param("operator") String operator);
}
