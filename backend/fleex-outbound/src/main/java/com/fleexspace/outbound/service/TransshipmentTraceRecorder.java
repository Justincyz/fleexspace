package com.fleexspace.outbound.service;

import com.fleexspace.outbound.domain.TransshipmentTrace;
import com.fleexspace.outbound.repo.TransshipmentTraceRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 拦截留痕记录器（REQUIRES_NEW 独立事务）：出库被「未收齐」拦截时主事务回滚，
 * 拦截事实本身必须留痕不能随之消失——口径同 WP-04 的阻塞原因独立事务落痕。
 */
@Component
public class TransshipmentTraceRecorder {

    private final TransshipmentTraceRepository traceRepository;

    public TransshipmentTraceRecorder(TransshipmentTraceRepository traceRepository) {
        this.traceRepository = traceRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordBlocked(Long tenantId, Long orderId, String status, String remark, String operator) {
        TransshipmentTrace trace = new TransshipmentTrace();
        trace.setTenantId(tenantId);
        trace.setTransshipmentOrderId(orderId);
        trace.setAction("SHIP_BLOCKED");
        trace.setFromStatus(status);
        trace.setToStatus(status);
        trace.setRemark(remark);
        trace.setCreatedBy(operator);
        trace.setUpdatedBy(operator);
        traceRepository.save(trace);
    }
}
