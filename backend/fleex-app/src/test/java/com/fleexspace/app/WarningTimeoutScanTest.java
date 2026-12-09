package com.fleexspace.app;

import com.fleexspace.billing.service.WarningTimeoutScanService;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.WaveOrderRepository;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningMessage;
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
import static org.junit.jupiter.api.Assertions.assertNull;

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
    @Autowired
    WaveOrderRepository waveRepository;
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

    private WaveOrder wave(long tid, String docNo, WaveOrder.Status status) {
        WaveOrder w = new WaveOrder();
        w.setTenantId(tid);
        w.setDocNo(docNo);
        w.setWarehouseId(501L);
        w.setType(WaveOrder.Type.MANUAL);
        w.setStatus(status);
        return waveRepository.save(w);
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
    void scan_stalePendingReview_generatesPickingTimeout_freshReviewSkip_pickingNoRegression_repeatDedupes() {
        // 拣货超时状态集扩围（总控再裁定 2026-12-09，O-30-01 建议①）：PENDING_REVIEW（拣后复核）
        // 并入 DROPSHIP_PICKING_TIMEOUT——复核滞留独立滞满阈值才触发，起算点 = 进入复核时的 updatedAt。
        long tid = newTenant();
        timeoutRule(tid);
        Instant stale = Instant.now().minus(30, ChronoUnit.HOURS);
        OutboundOrder review = outbound(tid, "WS-OUT-REVIEW", OutboundOrder.WmsStatus.PENDING_REVIEW);
        outbound(tid, "WS-OUT-REVIEW-FRESH", OutboundOrder.WmsStatus.PENDING_REVIEW);
        OutboundOrder picking = outbound(tid, "WS-OUT-PICK2", OutboundOrder.WmsStatus.PICKING);
        backdate("OutboundOrder", review.getId(), stale);
        backdate("OutboundOrder", picking.getId(), stale);

        // 陈旧复核单 + 陈旧拣货单各生成一条拣货超时；新鲜复核单不生成
        assertEquals(2, scanService.scanTenant(tid, Instant.now()));
        assertEquals(2, messageCount(tid));
        var list = messageService.list(tid, new WarningMessageService.MessageFilter(
                null, null, null, null, null, null, null, null, null));
        var reviewMsg = list.stream().filter(m -> "WS-OUT-REVIEW".equals(m.getDocNo())).findFirst()
                .orElseThrow(() -> new AssertionError("复核滞留单未生成预警消息"));
        assertEquals("DROPSHIP_PICKING_TIMEOUT", reviewMsg.getWarningType());
        assertEquals("OUTBOUND_ORDER", reviewMsg.getDocType());
        assertEquals(501L, reviewMsg.getWarehouseId());
        assertEquals(601L, reviewMsg.getCustomerId());
        // 重复扫描：未处理消息在队，去重不重复生成
        assertEquals(0, scanService.scanTenant(tid, Instant.now()));
        assertEquals(2, messageCount(tid));
    }

    @Test
    void scan_staleOpenWave_generatesNullCustomerMessage_freshAndDoneSkip_repeatDedupes() {
        // 波次单拣货超时落点（总控裁定 2026-12-08）：绑波次单据 + 仓库、客户为空。
        long tid = newTenant();
        ruleService.create(tid, new WarningRuleService.SaveCommand("波次拣货超时规则",
                WarningRule.RemindType.SYSTEM_NOTICE, null,
                List.of(new WarningConditionSpec(WarningCondition.WAVE_PICKING_TIMEOUT, 24)), true), "test");
        Instant stale = Instant.now().minus(30, ChronoUnit.HOURS);
        WaveOrder old = wave(tid, "WAV00000011", WaveOrder.Status.OPEN);
        wave(tid, "WAV00000012", WaveOrder.Status.OPEN);
        WaveOrder done = wave(tid, "WAV00000013", WaveOrder.Status.PICKING_DONE);
        backdate("WaveOrder", old.getId(), stale);
        backdate("WaveOrder", done.getId(), stale);

        assertEquals(1, scanService.scanTenant(tid, Instant.now()));
        var list = messageService.list(tid, new WarningMessageService.MessageFilter(
                null, null, null, null, null, null, null, null, null));
        assertEquals(1, list.size());
        WarningMessage m = list.get(0);
        assertEquals("WAVE_PICKING_TIMEOUT", m.getWarningType());
        assertEquals("WAV00000011", m.getDocNo());
        assertEquals("WAVE_ORDER", m.getDocType());
        assertEquals(501L, m.getWarehouseId());
        assertNull(m.getCustomerId());
        // 重复扫描：未处理消息在队，去重不重复生成
        assertEquals(0, scanService.scanTenant(tid, Instant.now()));
        assertEquals(1, messageCount(tid));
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
