package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.WarningMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface WarningMessageRepository extends JpaRepository<WarningMessage, Long> {

    Optional<WarningMessage> findByTenantIdAndId(Long tenantId, Long id);

    /**
     * 队列组合筛选（P0009 §一.3：提醒类型/状态/处理人/仓库/客户/规则/单据号/预警时间）：
     * 离散参数均可空，空即不筛；时间窗为 [warnedFrom, warnedTo) 由服务层以宽界兜底
     * （Instant 空参在 PG 下无法推断参数类型，故不在查询内做 is null 判定）；
     * 按预警时间倒序（新消息在前）。
     */
    @Query("select m from WarningMessage m where m.tenantId = :tenantId "
            + "and (:warningType is null or m.warningType = :warningType) "
            + "and (:status is null or m.status = :status) "
            + "and (:handlerId is null or m.handlerId = :handlerId) "
            + "and (:warehouseId is null or m.warehouseId = :warehouseId) "
            + "and (:customerId is null or m.customerId = :customerId) "
            + "and (:ruleId is null or m.ruleId = :ruleId) "
            + "and (:docNo is null or m.docNo = :docNo) "
            + "and m.warnedAt >= :warnedFrom "
            + "and m.warnedAt < :warnedTo "
            + "order by m.warnedAt desc, m.id desc")
    List<WarningMessage> search(@Param("tenantId") Long tenantId,
                                @Param("warningType") String warningType,
                                @Param("status") WarningMessage.Status status,
                                @Param("handlerId") Long handlerId,
                                @Param("warehouseId") Long warehouseId,
                                @Param("customerId") Long customerId,
                                @Param("ruleId") Long ruleId,
                                @Param("docNo") String docNo,
                                @Param("warnedFrom") Instant warnedFrom,
                                @Param("warnedTo") Instant warnedTo);

    /** 去重口径（暂行，P0009 §四开放项）：同规则 × 同单据 × 同条件存在未处理消息即视为已生成。 */
    boolean existsByTenantIdAndRuleIdAndDocNoAndWarningTypeAndStatus(
            Long tenantId, Long ruleId, String docNo, String warningType, WarningMessage.Status status);

    /** 推送聚合：某规则下全部待推送消息（按预警时间升序合并为一条推送）。 */
    List<WarningMessage> findByTenantIdAndRuleIdAndPushStatusOrderByWarnedAtAsc(
            Long tenantId, Long ruleId, WarningMessage.PushStatus pushStatus);

    /**
     * 深挖五十八轮（§176 登记接续）：可认领消息——PENDING，或认领已过期
     * （发送实例崩溃留下的陈旧 SENDING，push_claimed_at 早于 staleBefore
     * 或为空）。按预警时间升序同聚合口径。
     */
    @Query("select m from WarningMessage m where m.tenantId = :tenantId and m.ruleId = :ruleId "
            + "and (m.pushStatus = com.fleexspace.platform.domain.WarningMessage.PushStatus.PENDING "
            + "or (m.pushStatus = com.fleexspace.platform.domain.WarningMessage.PushStatus.SENDING "
            + "and (m.pushClaimedAt is null or m.pushClaimedAt < :staleBefore))) "
            + "order by m.warnedAt asc, m.id asc")
    List<WarningMessage> findClaimableForPush(@Param("tenantId") Long tenantId,
                                              @Param("ruleId") Long ruleId,
                                              @Param("staleBefore") Instant staleBefore);

    /**
     * 深挖五十八轮：推送认领条件更新——仅当仍为 PENDING 或陈旧 SENDING 时
     * 置 SENDING 并落认领时刻；多实例并发只有一个赢家（返回 1），
     * 输家落空（返回 0）不得发送，防同一聚合双发。
     */
    @Modifying
    @Transactional
    @Query("update WarningMessage m set "
            + "m.pushStatus = com.fleexspace.platform.domain.WarningMessage.PushStatus.SENDING, "
            + "m.pushClaimedAt = :claimedAt where m.tenantId = :tenantId and m.id = :id "
            + "and (m.pushStatus = com.fleexspace.platform.domain.WarningMessage.PushStatus.PENDING "
            + "or (m.pushStatus = com.fleexspace.platform.domain.WarningMessage.PushStatus.SENDING "
            + "and (m.pushClaimedAt is null or m.pushClaimedAt < :staleBefore)))")
    int claimForPush(@Param("tenantId") Long tenantId, @Param("id") Long id,
                     @Param("claimedAt") Instant claimedAt,
                     @Param("staleBefore") Instant staleBefore);

    /**
     * 深挖五十六轮（§149 预警推送陈旧回写销项）+ 深挖五十八轮围栏：推送结果
     * 条件回写——只动 push_status/push_error/pushed_at/push_claimed_at 且仅当
     * 仍为本实例认领的 SENDING（push_claimed_at 与认领时刻一致），发送窗口内
     * 运营标记已处理（status/handler）不被覆盖；认领已被回收重发的行落空，
     * 不重复覆盖新认领者的结果。返回实际迁移行数。
     */
    @Modifying
    @Transactional
    @Query("update WarningMessage m set m.pushStatus = :to, m.pushError = :error, "
            + "m.pushedAt = :pushedAt, m.pushClaimedAt = null "
            + "where m.tenantId = :tenantId and m.id = :id "
            + "and m.pushStatus = com.fleexspace.platform.domain.WarningMessage.PushStatus.SENDING "
            + "and m.pushClaimedAt = :claimedAt")
    int updatePushOutcome(@Param("tenantId") Long tenantId, @Param("id") Long id,
                          @Param("to") WarningMessage.PushStatus to,
                          @Param("error") String error,
                          @Param("pushedAt") Instant pushedAt,
                          @Param("claimedAt") Instant claimedAt);

    /** 推送兜底冲刷：租户下有待推送消息的规则 id 集合。 */
    @Query("select distinct m.ruleId from WarningMessage m "
            + "where m.tenantId = :tenantId and m.pushStatus = :pushStatus")
    List<Long> findRuleIdsWithPushStatus(@Param("tenantId") Long tenantId,
                                         @Param("pushStatus") WarningMessage.PushStatus pushStatus);

    /**
     * 深挖五十八轮：冲刷候选规则——有 PENDING 或陈旧 SENDING（崩溃认领待回收）
     * 的规则，flushPending 据此回收陈旧认领不永久卡死。
     */
    @Query("select distinct m.ruleId from WarningMessage m where m.tenantId = :tenantId "
            + "and (m.pushStatus = com.fleexspace.platform.domain.WarningMessage.PushStatus.PENDING "
            + "or (m.pushStatus = com.fleexspace.platform.domain.WarningMessage.PushStatus.SENDING "
            + "and (m.pushClaimedAt is null or m.pushClaimedAt < :staleBefore)))")
    List<Long> findRuleIdsWithClaimablePush(@Param("tenantId") Long tenantId,
                                            @Param("staleBefore") Instant staleBefore);
}
