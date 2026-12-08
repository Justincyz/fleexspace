package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.WarningMessage;
import com.fleexspace.platform.repo.WarningMessageRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 预警消息队列（P0009 §一.3）：呈现与处理闭环——标记已处理 / 标记待处理（可回退）。
 *
 * <p>处理流转细节为 P0009 §四开放项，本实现暂行口径（总控裁定，待实测修订）：
 * 处理人 = 执行标记动作的当前登录员工（REST 层解析后传入），标记时落名 + 落时间；
 * 已处理再标记为幂等返回不改写首次处理痕；回退待处理时清空处理人/处理时间。
 */
@Service
public class WarningMessageService {

    private final WarningMessageRepository repository;

    public WarningMessageService(WarningMessageRepository repository) {
        this.repository = repository;
    }

    /** 队列筛选面（批次X §六）：各参数可空，空即不筛；时间窗 [from, to)。 */
    public record MessageFilter(String warningType, WarningMessage.Status status, Long handlerId,
                                Long warehouseId, Long customerId, Long ruleId, String docNo,
                                Instant warnedFrom, Instant warnedTo) {
    }

    @Transactional(readOnly = true)
    public List<WarningMessage> list(Long tenantId, MessageFilter filter) {
        // 时间窗空界以宽界兜底（仓储查询对 Instant 不做 is null 判定，见仓储注释）
        Instant from = filter.warnedFrom() != null ? filter.warnedFrom() : Instant.EPOCH;
        Instant to = filter.warnedTo() != null ? filter.warnedTo()
                : Instant.now().plus(36500, java.time.temporal.ChronoUnit.DAYS);
        return repository.search(tenantId, filter.warningType(), filter.status(), filter.handlerId(),
                filter.warehouseId(), filter.customerId(), filter.ruleId(), filter.docNo(),
                from, to);
    }

    @Transactional(readOnly = true)
    public WarningMessage get(Long tenantId, Long messageId) {
        return repository.findByTenantIdAndId(tenantId, messageId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "预警消息不存在: " + messageId));
    }

    /** 标记已处理：处理人取当前登录员工（handlerId/handlerName 由 REST 层从登录身份解析）。 */
    @Transactional
    public WarningMessage markHandled(Long tenantId, Long messageId, Long handlerId, String handlerName) {
        WarningMessage m = get(tenantId, messageId);
        if (m.getStatus() == WarningMessage.Status.HANDLED) {
            return m;
        }
        m.setStatus(WarningMessage.Status.HANDLED);
        m.setHandlerId(handlerId);
        m.setHandlerName(handlerName);
        m.setHandledAt(Instant.now());
        m.setUpdatedBy(handlerName);
        return repository.save(m);
    }

    /** 标记待处理（回退）：清空处理痕，消息重回待处理队列。 */
    @Transactional
    public WarningMessage markPending(Long tenantId, Long messageId, String operator) {
        WarningMessage m = get(tenantId, messageId);
        if (m.getStatus() == WarningMessage.Status.PENDING) {
            return m;
        }
        m.setStatus(WarningMessage.Status.PENDING);
        m.setHandlerId(null);
        m.setHandlerName(null);
        m.setHandledAt(null);
        m.setUpdatedBy(operator);
        return repository.save(m);
    }
}
