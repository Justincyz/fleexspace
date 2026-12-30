package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.WarningRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface WarningRuleRepository extends JpaRepository<WarningRule, Long> {

    Optional<WarningRule> findByTenantIdAndId(Long tenantId, Long id);

    List<WarningRule> findByTenantIdOrderByIdAsc(Long tenantId);

    /** 评估入口：仅启用规则参与命中判定（停用规则不产生消息）。 */
    List<WarningRule> findByTenantIdAndEnabledTrueOrderByIdAsc(Long tenantId);

    /**
     * 深挖五十六轮（§149 预警推送陈旧回写销项）：lastPushAt 单字段单调更新——
     * 发送窗口内规则改名/停用/改目标不被陈旧快照整实体 merge 覆盖，
     * 且不把较新的 lastPushAt 回拨（限流门控不倒退）。
     */
    @Modifying
    @Transactional
    @Query("update WarningRule r set r.lastPushAt = :pushedAt "
            + "where r.tenantId = :tenantId and r.id = :id "
            + "and (r.lastPushAt is null or r.lastPushAt < :pushedAt)")
    int updateLastPushAt(@Param("tenantId") Long tenantId, @Param("id") Long id,
                         @Param("pushedAt") Instant pushedAt);
}
