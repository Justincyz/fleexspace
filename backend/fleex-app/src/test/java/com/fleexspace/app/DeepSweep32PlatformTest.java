package com.fleexspace.app;

import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.domain.RechargeVoucherAttachment;
import com.fleexspace.billing.repo.RechargeOrderRepository;
import com.fleexspace.billing.repo.RechargeVoucherAttachmentRepository;
import com.fleexspace.billing.service.VoucherRetentionService;
import com.fleexspace.integration.domain.IntegrationConnectionWarehouse;
import com.fleexspace.integration.domain.PlatformOrderRule;
import com.fleexspace.integration.repo.IntegrationConnectionWarehouseRepository;
import com.fleexspace.integration.repo.PlatformOrderRuleRepository;
import com.fleexspace.integration.service.IntegrationOutboxService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖三十二轮（§151 接续登记）：outbox 入队 dedup 原子性（并发同键
 * 后到者回幂等命中、不撞唯一约束连坐调用方事务）、规则动作漂移口径
 * （摄入动作快照 vs 现行规则）、SENDING 状态与认领字段、凭证保留期
 * 清理。TDD 先红后绿。
 */
class DeepSweep32PlatformTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d32-op";

    @Autowired IntegrationOutboxService outboxService;
    @Autowired IntegrationConnectionRepository connectionRepository;
    @Autowired IntegrationMessageRepository messageRepository;
    @Autowired OrderPoolEntryRepository poolRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired OrderPoolService poolService;
    @Autowired PlatformOrderRuleRepository ruleRepository;
    @Autowired IntegrationConnectionWarehouseRepository scopeRepository;
    @Autowired RechargeOrderRepository rechargeRepository;
    @Autowired RechargeVoucherAttachmentRepository voucherRepository;
    @Autowired VoucherRetentionService voucherRetentionService;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    private long tenant() {
        return 990_320_000L + SEQ.incrementAndGet();
    }

    @Test
    void outboxEnqueue_concurrentSameDedupKey_loserGetsIdempotentHitNotConstraintViolation()
            throws Exception {
        long tid = tenant();
        IntegrationConnection conn = new IntegrationConnection();
        conn.setTenantId(tid);
        conn.setCustomerId(1L);
        conn.setSourceSystemCode("ERP-D32-A");
        conn.setStatus(IntegrationConnection.Status.ACTIVE);
        conn.setCallbackUrl("https://example.invalid/cb");
        conn.setApprovedBy(OP);
        conn.setCreatedBy(OP);
        conn.setUpdatedBy(OP);
        conn = connectionRepository.save(conn);

        OrderPoolEntry pool = new OrderPoolEntry();
        pool.setTenantId(tid);
        pool.setDocNo("POOL-D32-ENQ");
        pool.setConnectionId(conn.getId());
        pool.setCustomerId(1L);
        pool.setExternalOrderNo("EXT-D32-ENQ");
        pool.setBusinessIdentityKey("ID-D32-ENQ");
        pool.setStatus(OrderPoolEntry.Status.PENDING_RELEASE);
        pool.setPayloadFingerprint("fp-d32-enq");
        pool.setCreatedBy(OP);
        pool.setUpdatedBy(OP);
        pool = poolRepository.save(pool);
        OrderPoolEntry poolRef = pool;

        // 赢家在调用方事务内入队后故意迟提交；输家同键入队——
        // 修复前输家先查未见未提交行、插入撞唯一约束整事务回滚（500）；
        // 修复后输家等 dedup 锁、赢家提交后回幂等命中 created=false。
        CountDownLatch winnerEnqueued = new CountDownLatch(1);
        ExecutorService exec = Executors.newFixedThreadPool(2);
        try {
            Future<IntegrationOutboxService.EnqueueResult> winner = exec.submit(() ->
                    new TransactionTemplate(transactionManager).execute(status -> {
                        var r = outboxService.enqueueReturningNew(tid, poolRef,
                                IntegrationCanonical.IntegrationEventType.ORDER_ACCEPTED_TO_POOL,
                                "{\"event\":\"ORDER_ACCEPTED_TO_POOL\"}", OP);
                        winnerEnqueued.countDown();
                        try {
                            Thread.sleep(800);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return r;
                    }));
            Future<IntegrationOutboxService.EnqueueResult> loser = exec.submit(() -> {
                winnerEnqueued.await(10, TimeUnit.SECONDS);
                return outboxService.enqueueReturningNew(tid, poolRef,
                        IntegrationCanonical.IntegrationEventType.ORDER_ACCEPTED_TO_POOL,
                        "{\"event\":\"ORDER_ACCEPTED_TO_POOL\"}", OP);
            });
            var winnerResult = winner.get(60, TimeUnit.SECONDS);
            var loserResult = loser.get(60, TimeUnit.SECONDS);
            assertTrue(winnerResult.created(), "赢家真入队");
            assertFalse(loserResult.created(), "输家回幂等命中而非撞约束回滚");
            assertEquals(winnerResult.message().getId(), loserResult.message().getId(),
                    "两回执同消息行");
        } finally {
            exec.shutdownNow();
        }
        List<IntegrationMessage> rows = messageRepository.findByTenantIdOrderByIdDesc(tid);
        assertEquals(1, rows.size(), "同 dedup 键只落一条 outbox");
        assertEquals(IntegrationMessage.Status.PENDING, rows.get(0).getStatus());
        assertTrue(rows.get(0).getNextRetryAt().isBefore(Instant.now().plusSeconds(60)));
    }

    private IntegrationConnection connection(long tid, String source) {
        IntegrationConnection conn = new IntegrationConnection();
        conn.setTenantId(tid);
        conn.setCustomerId(1L);
        conn.setSourceSystemCode(source);
        conn.setStatus(IntegrationConnection.Status.ACTIVE);
        conn.setApprovedBy(OP);
        conn.setCreatedBy(OP);
        conn.setUpdatedBy(OP);
        return connectionRepository.save(conn);
    }

    private void scope(long tid, long connectionId, long warehouseId) {
        IntegrationConnectionWarehouse row = new IntegrationConnectionWarehouse();
        row.setTenantId(tid);
        row.setConnectionId(connectionId);
        row.setWarehouseId(warehouseId);
        row.setCreatedBy(OP);
        row.setUpdatedBy(OP);
        scopeRepository.save(row);
    }

    @Test
    void claimLease_setsSendingWithClaimFields_fenceClears() {
        long tid = tenant();
        IntegrationMessage msg = new IntegrationMessage();
        msg.setTenantId(tid);
        msg.setDirection(IntegrationMessage.Direction.OUTBOUND);
        msg.setConnectionId(1L);
        msg.setMessageType("ORDER_ACCEPTED_TO_POOL");
        msg.setDedupKey("D32-SENDING-1");
        msg.setPayloadJson("{}");
        msg.setStatus(IntegrationMessage.Status.PENDING);
        msg.setNextRetryAt(Instant.now().minusSeconds(1));
        msg.setCreatedBy(OP);
        msg.setUpdatedBy(OP);
        msg = messageRepository.save(msg);
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Instant lease = now.plusSeconds(300);

        assertEquals(1, messageRepository.claimLease(msg.getId(), tid,
                IntegrationMessage.Direction.OUTBOUND, "ORDER_ACCEPTED_TO_POOL",
                IntegrationMessage.Status.PENDING, IntegrationMessage.Status.SENDING,
                now, lease, "claimer-a"));
        IntegrationMessage claimed = messageRepository.findById(msg.getId()).orElseThrow();
        assertEquals(IntegrationMessage.Status.SENDING, claimed.getStatus(),
                "认领置 SENDING 与退避等待可区分");
        assertEquals("claimer-a", claimed.getClaimedBy());
        assertEquals(now, claimed.getClaimedAt());
        assertEquals(lease, claimed.getLeaseUntil());
        assertEquals(null, claimed.getOutcome(), "不再写 LEASE_CLAIMED 标记");

        // 租约内第二认领 SKIP；过期接管成功且认领人更新
        assertEquals(0, messageRepository.claimLease(msg.getId(), tid,
                IntegrationMessage.Direction.OUTBOUND, "ORDER_ACCEPTED_TO_POOL",
                IntegrationMessage.Status.PENDING, IntegrationMessage.Status.SENDING,
                now.plusSeconds(1), lease.plusSeconds(1), "claimer-b"));
        Instant later = lease.plusSeconds(1);
        Instant lease2 = later.plusSeconds(300);
        assertEquals(1, messageRepository.claimLease(msg.getId(), tid,
                IntegrationMessage.Direction.OUTBOUND, "ORDER_ACCEPTED_TO_POOL",
                IntegrationMessage.Status.PENDING, IntegrationMessage.Status.SENDING,
                later, lease2, "claimer-b"));
        // 陈旧围栏落空，接管者退避回 PENDING 且认领字段清空
        assertEquals(0, messageRepository.rescheduleRetryFenced(msg.getId(), tid,
                IntegrationMessage.Status.SENDING, IntegrationMessage.Status.PENDING,
                0, lease, Instant.now().plusSeconds(60), "stale", Instant.now(), "claimer-a"));
        assertEquals(1, messageRepository.rescheduleRetryFenced(msg.getId(), tid,
                IntegrationMessage.Status.SENDING, IntegrationMessage.Status.PENDING,
                0, lease2, Instant.now().plusSeconds(60), "boom", Instant.now(), "claimer-b"));
        IntegrationMessage after = messageRepository.findById(msg.getId()).orElseThrow();
        assertEquals(IntegrationMessage.Status.PENDING, after.getStatus());
        assertEquals(null, after.getClaimedBy());
        assertEquals(null, after.getClaimedAt());
        assertEquals(null, after.getLeaseUntil());
    }

    private PlatformOrderRule rule(long tid, long warehouseId, String channel) {
        PlatformOrderRule r = new PlatformOrderRule();
        r.setTenantId(tid);
        r.setCustomerId(1L);
        r.setName("D32规则");
        r.setEnabled(true);
        r.setPriority(1);
        r.setDelayHours(2);
        r.setWarehouseId(warehouseId);
        r.setChannelCode(channel);
        r.setConditionsJson("{\"recipientCountries\":[\"US\"]}");
        r.setCreatedBy(OP);
        r.setUpdatedBy(OP);
        return ruleRepository.save(r);
    }

    private OrderPoolEntry duePool(long tid, String docNo, long connectionId, long ruleId,
                                   String actionSnapshotJson) {
        OrderPoolEntry p = new OrderPoolEntry();
        p.setTenantId(tid);
        p.setDocNo(docNo);
        p.setConnectionId(connectionId);
        p.setCustomerId(1L);
        p.setExternalOrderNo("EXT-" + docNo);
        p.setBusinessIdentityKey("ID-" + docNo);
        p.setStatus(OrderPoolEntry.Status.PENDING_RELEASE);
        p.setPayloadFingerprint("fp-" + docNo);
        p.setMatchedRuleId(ruleId);
        p.setRuleDueAt(Instant.now().minusSeconds(60));
        p.setRuleMatchContextJson("{\"platformCode\":\"shopify\",\"siteCode\":null,"
                + "\"storeCode\":\"d32.myshopify.com\",\"recipientCountry\":\"US\","
                + "\"recipientState\":\"CA\",\"recipientCity\":\"LA\","
                + "\"recipientZip\":\"90001\",\"skus\":[\"SKU-D32\"],"
                + "\"estimatedWeightKg\":1.5,\"trackingNo\":null,\"orderTags\":[],"
                + "\"platformCarrierCode\":null,\"platformWarehouseCode\":null}");
        p.setRuleActionSnapshotJson(actionSnapshotJson);
        p.setCreatedBy(OP);
        p.setUpdatedBy(OP);
        return poolRepository.save(p);
    }

    @Test
    void applyDueRules_actionDrifted_appliesIngestSnapshotNotCurrentRule() {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D32-B");
        scope(tid, conn.getId(), 11L);
        scope(tid, conn.getId(), 22L);
        // 摄入时动作=仓11/UPS/自动审核开；摄入后规则被改仓22/FEDEX/自动审核关
        PlatformOrderRule r = rule(tid, 22L, "FEDEX");
        r.setAutoAudit(false);
        ruleRepository.save(r);
        OrderPoolEntry p = duePool(tid, "POOL-D32-ACTION", conn.getId(), r.getId(),
                "{\"warehouseId\":11,\"channelCode\":\"UPS\","
                        + "\"labelType\":\"WAREHOUSE_LABEL\",\"autoAudit\":true}");

        var result = poolService.applyDueRules(tid, null, OP);

        assertEquals(1, result.applied());
        OrderPoolEntry after = poolRepository.findById(p.getId()).orElseThrow();
        assertEquals(11L, after.getWarehouseId(), "按摄入动作快照分仓，不随现行规则改道");
        assertEquals("UPS", after.getChannelCode());
        assertTrue(after.isRuleAutoAudit(), "自动审核按快照");
    }

    @Test
    void applyDueRules_actionSnapshotCorrupt_skippedWithLanding() {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D32-C");
        scope(tid, conn.getId(), 11L);
        PlatformOrderRule r = rule(tid, 11L, "UPS");
        OrderPoolEntry p = duePool(tid, "POOL-D32-CORRUPT", conn.getId(), r.getId(),
                "{not-json");

        var result = poolService.applyDueRules(tid, null, OP);

        assertEquals(0, result.applied(), "动作快照损坏不得猜现行动作应用");
        assertEquals(1, result.skipped());
        OrderPoolEntry after = poolRepository.findById(p.getId()).orElseThrow();
        assertEquals(null, after.getMatchedRuleId(), "清命中痕留待人工");
        assertEquals(null, after.getRuleActionSnapshotJson());
    }

    private RechargeVoucherAttachment voucher(long tid, long rechargeId, String key,
                                              int ageDays) {
        RechargeVoucherAttachment v = new RechargeVoucherAttachment();
        v.setTenantId(tid);
        v.setRechargeOrderId(rechargeId);
        v.setCustomerId(1L);
        v.setFileName("voucher.pdf");
        v.setExtension("pdf");
        v.setSizeBytes(1234L);
        v.setStorageKey(key);
        v.setStatus(RechargeVoucherAttachment.Status.READY);
        v.setScanStatus(AnnouncementAttachment.ScanStatus.PASSED);
        v.setUploadedBy(OP);
        v.setCreatedBy(OP);
        v.setUpdatedBy(OP);
        v = voucherRepository.save(v);
        jdbc.update("update bl_recharge_voucher_attachment set created_at = ? where id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(ageDays * 86400L)),
                v.getId());
        return v;
    }

    private RechargeOrder recharge(long tid, String docNo, RechargeOrder.Status status) {
        RechargeOrder o = new RechargeOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(1L);
        o.setCurrency("USD");
        o.setAmount(new java.math.BigDecimal("100.0000"));
        o.setStatus(status);
        o.setCreatedBy(OP);
        o.setUpdatedBy(OP);
        return rechargeRepository.save(o);
    }

    @Test
    void voucherRetention_dryRunReportsOnly_realRunRemovesTerminalOldOnly() {
        long tid = tenant();
        RechargeOrder approved = recharge(tid, "RC-D32-OK", RechargeOrder.Status.APPROVED);
        RechargeOrder pending = recharge(tid, "RC-D32-PEND", RechargeOrder.Status.PENDING);
        RechargeVoucherAttachment oldTerminal = voucher(tid, approved.getId(),
                "d3200000000000000000000000000001", 400);
        RechargeVoucherAttachment oldPending = voucher(tid, pending.getId(),
                "d3200000000000000000000000000002", 400);
        RechargeVoucherAttachment freshTerminal = voucher(tid, approved.getId(),
                "d3200000000000000000000000000003", 10);

        // 保留期 0 = 关闭；dry-run 只报不删
        assertFalse(voucherRetentionService.cleanup(0, false, OP).enabled());
        var dry = voucherRetentionService.cleanup(365, true, OP);
        assertTrue(dry.candidates() >= 1);
        assertEquals(0, dry.removed());
        assertEquals(RechargeVoucherAttachment.Status.READY,
                voucherRepository.findById(oldTerminal.getId()).orElseThrow().getStatus());

        var real = voucherRetentionService.cleanup(365, false, OP);
        assertTrue(real.removed() >= 1);
        RechargeVoucherAttachment removed =
                voucherRepository.findById(oldTerminal.getId()).orElseThrow();
        assertEquals(RechargeVoucherAttachment.Status.REMOVED, removed.getStatus(),
                "终态单超保留期凭证标 REMOVED");
        assertTrue(removed.getRemovedAt() != null);
        assertEquals(OP, removed.getRemovedBy());
        assertFalse(removed.isDownloadable());
        assertEquals(RechargeVoucherAttachment.Status.READY,
                voucherRepository.findById(oldPending.getId()).orElseThrow().getStatus(),
                "待审单凭证永不清理");
        assertEquals(RechargeVoucherAttachment.Status.READY,
                voucherRepository.findById(freshTerminal.getId()).orElseThrow().getStatus(),
                "未超保留期不清理");
        // 容量计量随 REMOVED 释放：本租户只剩待审+新鲜两份
        assertEquals(2468L, voucherRepository.sumStoredBytesByTenantId(tid));
        assertFalse(voucherRepository.findLiveStorageKeys().contains("d3200000000000000000000000000001"),
                "REMOVED 排除活引用集，残留文件归孤儿对账");
    }
}
