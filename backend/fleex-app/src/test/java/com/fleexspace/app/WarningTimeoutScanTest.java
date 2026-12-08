package com.fleexspace.app;

import com.fleexspace.billing.service.WarningTimeoutScanService;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningMessageService;
import com.fleexspace.platform.service.WarningRuleService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 预警超时扫描（总控暂行口径验证）：起算点 = 单据最近状态时间戳（updatedAt）、
 * 阈值取启用规则中的最小值收窄候选、去重键 = 规则×单据×条件（重复扫描不重复生成）。
 * updatedAt 回拨走 JPQL 更新（绕过 @PreUpdate），造景与真实停留时长等价。
 */
class WarningTimeoutScanTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    TenantService tenantService;
    @Autowired
    WarningRuleService ruleService;
    @Autowired
    WarningMessageService messageService;
    @Autowired
    WarningTimeoutScanService scanService;
    @Autowired
    InboundOrderRepository inboundRepository;
    @Autowired
    OutboundOrderRepository outboundRepository;
    @PersistenceContext
    EntityManager em;
    @Autowired
    PlatformTransactionManager txManager;

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-WS-" + n, "预警扫描租户" + n, "5PAE").getId();
    }

    private void timeoutRule(long tid) {
        ruleService.create(tid, new WarningRuleService.SaveCommand("超时扫描规则",
                WarningRule.RemindType.SYSTEM_NOTICE, null,
                List.of(new WarningConditionSpec(WarningCondition.INBOUND_PUTAWAY_TIMEOUT, 24),
                        new WarningConditionSpec(WarningCondition.DROPSHIP_PICKING_TIMEOUT, 24)), true), "test");
    }

    private InboundOrder inbound(long tid, String docNo, InboundOrder.Status status) {
        InboundOrder o = new InboundOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(601L);
        o.setWarehouseId(501L);
        o.setArrivalType(InboundOrder.ArrivalType.CARTON);
        o.setStatus(status);
        return inboundRepository.save(o);
    }

    private OutboundOrder outbound(long tid, String docNo, OutboundOrder.WmsStatus wmsStatus) {
        OutboundOrder o = new OutboundOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(601L);
        o.setWarehouseId(501L);
        o.setChannelCode("SCAN-CH");
        o.setWmsStatus(wmsStatus);
        return outboundRepository.save(o);
    }

    void backdate(String entity, long id, Instant when) {
        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            em.createQuery("update " + entity + " e set e.updatedAt = :w where e.id = :id")
                    .setParameter("w", when).setParameter("id", id).executeUpdate();
            em.flush();
            em.clear();
        });
    }

    private int messageCount(long tid) {
        return messageService.list(tid, new WarningMessageService.MessageFilter(
                null, null, null, null, null, null, null, null, null)).size();
    }

    @Test
    void scan_staleDocsGenerate_freshDocsSkip_repeatScanDedupes() {
        long tid = newTenant();
        timeoutRule(tid);
        Instant stale = Instant.now().minus(30, ChronoUnit.HOURS);
        InboundOrder old = inbound(tid, "WS-IN-OLD", InboundOrder.Status.RECEIVED);
        inbound(tid, "WS-IN-FRESH", InboundOrder.Status.RECEIVED);
        OutboundOrder picking = outbound(tid, "WS-OUT-PICK", OutboundOrder.WmsStatus.PICKING);
        outbound(tid, "WS-OUT-DONE", OutboundOrder.WmsStatus.SHIPPED);
        backdate("InboundOrder", old.getId(), stale);
        backdate("OutboundOrder", picking.getId(), stale);

        assertEquals(2, scanService.scanTenant(tid, Instant.now()));
        assertEquals(2, messageCount(tid));
        var types = messageService.list(tid, new WarningMessageService.MessageFilter(
                null, null, null, null, null, null, null, null, null)).stream()
                .map(m -> m.getWarningType()).sorted().toList();
        assertEquals(List.of("DROPSHIP_PICKING_TIMEOUT", "INBOUND_PUTAWAY_TIMEOUT"), types);
        // 重复扫描：未处理消息在队，去重不重复生成
        assertEquals(0, scanService.scanTenant(tid, Instant.now()));
        assertEquals(2, messageCount(tid));
    }

    @Test
    void scan_noEnabledRule_noCandidates() {
        long tid = newTenant();
        InboundOrder old = inbound(tid, "WS-IN-NORULE", InboundOrder.Status.RECEIVED);
        backdate("InboundOrder", old.getId(), Instant.now().minus(72, ChronoUnit.HOURS));
        assertEquals(0, scanService.scanTenant(tid, Instant.now()));
        assertEquals(0, messageCount(tid));
    }
}
