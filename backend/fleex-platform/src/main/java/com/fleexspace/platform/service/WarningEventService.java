package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.WarningEvent;
import com.fleexspace.platform.repo.WarningEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 预警事件（TC-WP01-015）：触发即落记录、可查、可标记已处理。
 * 记录底座在本服务；余额预警等触发源在计费包（WP-07/09）接入后调用 record。
 */
@Service
public class WarningEventService {

    private final WarningEventRepository repository;

    public WarningEventService(WarningEventRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public WarningEvent record(Long tenantId, String warningType, Long customerId, String message) {
        WarningEvent e = new WarningEvent();
        e.setTenantId(tenantId);
        e.setWarningType(warningType);
        e.setCustomerId(customerId);
        e.setMessage(message);
        return repository.save(e);
    }

    /** 未处理预警（OMP 预警消息列表数据源）：复刻双端都产出，不做套餐缺口。 */
    @Transactional(readOnly = true)
    public List<WarningEvent> listUnhandled(Long tenantId) {
        return repository.findByTenantIdAndHandledFalseOrderByCreatedAtAsc(tenantId);
    }

    @Transactional(readOnly = true)
    public List<WarningEvent> listByCustomer(Long tenantId, Long customerId) {
        return repository.findByTenantIdAndCustomerIdOrderByCreatedAtAsc(tenantId, customerId);
    }

    /** 预警消息列表组合筛选（契约 v1.0.2 warnings 端点）：三筛选均可空，空即不筛；按创建时间升序。 */
    @Transactional(readOnly = true)
    public List<WarningEvent> list(Long tenantId, Long customerId, String warningType, Boolean handled) {
        return repository.search(tenantId, customerId, warningType, handled);
    }

    @Transactional
    public WarningEvent markHandled(Long tenantId, Long eventId) {
        WarningEvent e = repository.findByTenantIdAndId(tenantId, eventId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "预警事件不存在: " + eventId));
        e.setHandled(true);
        return repository.save(e);
    }
}
