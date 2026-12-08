package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.WarningMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    /** 推送兜底冲刷：租户下有待推送消息的规则 id 集合。 */
    @Query("select distinct m.ruleId from WarningMessage m "
            + "where m.tenantId = :tenantId and m.pushStatus = :pushStatus")
    List<Long> findRuleIdsWithPushStatus(@Param("tenantId") Long tenantId,
                                         @Param("pushStatus") WarningMessage.PushStatus pushStatus);
}
