package com.fleexspace.inbound.service;

import com.fleexspace.inbound.repo.InboundOrderRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 阻塞原因留痕记录器：收货被门拦截时异常会回滚调用方事务，若在同事务内写 blockedReason，
 * 留痕会随回滚一起消失（单据「停滞无声」）。故以独立事务（REQUIRES_NEW）先行落痕再抛异常，
 * 保证队列/页面上永远能看到单据为什么停住（异常必有落点）。
 */
@Component
public class BlockedReasonRecorder {

    private final InboundOrderRepository orderRepository;

    public BlockedReasonRecorder(InboundOrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(Long tenantId, Long orderId, String reason, String operator) {
        orderRepository.findByTenantIdAndId(tenantId, orderId).ifPresent(order -> {
            order.setBlockedReason(reason);
            order.setUpdatedBy(operator);
            orderRepository.save(order);
        });
    }
}
