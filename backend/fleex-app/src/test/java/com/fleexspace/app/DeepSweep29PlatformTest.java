package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationConnectionWarehouse;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformOrderRule;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.repo.IntegrationConnectionWarehouseRepository;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.repo.PlatformOrderRuleRepository;
import com.fleexspace.integration.repo.PlatformSkuMappingRepository;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.integration.service.PlatformConnectionService;
import com.fleexspace.integration.service.PlatformHealthService;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十九轮·平台面：syncShipped 逐单单事务（连接缺失不假报 SHIPPED、
 * 不连坐同批）、applyDueRules 到期复检规则仓范围（移出范围不清仓不应用、
 * 清痕+异常落点）、健康巡检/连接变更/映射 upsert 并发串行化计数只认真迁移。
 * TDD 先红后绿。
 */
class DeepSweep29PlatformTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d29-op";

    @Autowired OrderPoolService poolService;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired PlatformConnectionService platformConnectionService;
    @Autowired PlatformHealthService healthService;
    @Autowired OrderPoolEntryRepository poolRepository;
    @Autowired OutboundOrderRepository outboundRepository;
    @Autowired IntegrationConnectionRepository connectionRepository;
    @Autowired IntegrationConnectionWarehouseRepository scopeRepository;
    @Autowired IntegrationMessageRepository messageRepository;
    @Autowired IntegrationExceptionRepository exceptionRepository;
    @Autowired PlatformOrderRuleRepository ruleRepository;
    @Autowired PlatformConnectionRepository platformConnectionRepository;
    @Autowired PlatformSkuMappingRepository skuMappingRepository;

    private long tenant() {
        return 990_290_000L + SEQ.incrementAndGet();
    }

    private IntegrationConnection connection(long tid, String source,
                                             IntegrationConnection.Status status) {
        IntegrationConnection c = new IntegrationConnection();
        c.setTenantId(tid);
        c.setCustomerId(1L);
        c.setSourceSystemCode(source);
        c.setStatus(status);
        c.setApprovedBy(OP);
        c.setCreatedBy(OP);
        c.setUpdatedBy(OP);
        return connectionRepository.save(c);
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

    private OutboundOrder shippedOutbound(long tid, String docNo) {
        OutboundOrder o = new OutboundOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(1L);
        o.setWarehouseId(11L);
        o.setChannelCode("UPS");
        o.setOmsStatus(OutboundOrder.OmsStatus.SHIPPED);
        o.setCreatedBy(OP);
        o.setUpdatedBy(OP);
        return outboundRepository.save(o);
    }

    private OrderPoolEntry pool(long tid, String docNo, long connectionId,
                                OrderPoolEntry.Status status, Long outboundId) {
        OrderPoolEntry p = new OrderPoolEntry();
        p.setTenantId(tid);
        p.setDocNo(docNo);
        p.setConnectionId(connectionId);
        p.setCustomerId(1L);
        p.setWarehouseId(11L);
        p.setExternalOrderNo("EXT-" + docNo);
        p.setBusinessIdentityKey("ID-" + docNo);
        p.setStatus(status);
        p.setOutboundOrderId(outboundId);
        p.setPayloadFingerprint("fp-" + docNo);
        p.setCreatedBy(OP);
        p.setUpdatedBy(OP);
        return poolRepository.save(p);
    }

    private <T> List<T> concurrently(Callable<T> a, Callable<T> b) throws Exception {
        ExecutorService exec = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<T> fa = exec.submit(() -> {
                start.await();
                return a.call();
            });
            Future<T> fb = exec.submit(() -> {
                start.await();
                return b.call();
            });
            start.countDown();
            return List.of(fa.get(60, TimeUnit.SECONDS), fb.get(60, TimeUnit.SECONDS));
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void syncShipped_missingConnection_staysReleasedAndBatchContinues() {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D29-A",
                IntegrationConnection.Status.ACTIVE);
        OrderPoolEntry orphan = pool(tid, "POOL-D29-ORPHAN", 999_999_999L,
                OrderPoolEntry.Status.RELEASED, shippedOutbound(tid, "OUT-D29-1").getId());
        OrderPoolEntry normal = pool(tid, "POOL-D29-NORMAL", conn.getId(),
                OrderPoolEntry.Status.RELEASED, shippedOutbound(tid, "OUT-D29-2").getId());

        int synced = poolService.syncShipped(tid, OP);

        assertEquals(1, synced, "计数只认真迁移");
        assertEquals(OrderPoolEntry.Status.RELEASED,
                poolRepository.findById(orphan.getId()).orElseThrow().getStatus(),
                "连接不存在时不得先置 SHIPPED 再丢回传");
        assertEquals(OrderPoolEntry.Status.SHIPPED,
                poolRepository.findById(normal.getId()).orElseThrow().getStatus(),
                "同批正常单不连坐");
        long shippedEvents = messageRepository.findByTenantIdOrderByIdDesc(tid).stream()
                .filter(m -> "ORDER_SHIPPED".equals(m.getMessageType())).count();
        assertEquals(1, shippedEvents, "只有正常单入队 ORDER_SHIPPED");
        assertTrue(exceptionRepository
                        .findByTenantIdAndPoolEntryIdAndStatus(tid, orphan.getId(),
                                IntegrationExceptionRecord.Status.OPEN).stream()
                        .anyMatch(e -> e.getReason() != null
                                && e.getReason().contains("出库状态同步")),
                "连接缺失须有异常落点");
    }

    @Test
    void syncShipped_concurrentRuns_countOnlyRealTransition() throws Exception {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D29-B",
                IntegrationConnection.Status.ACTIVE);
        OrderPoolEntry p = pool(tid, "POOL-D29-CONC", conn.getId(),
                OrderPoolEntry.Status.RELEASED, shippedOutbound(tid, "OUT-D29-3").getId());

        List<Integer> counts = concurrently(() -> poolService.syncShipped(tid, OP),
                () -> poolService.syncShipped(tid, OP));

        assertEquals(1, counts.stream().mapToInt(Integer::intValue).sum(),
                "并发双跑只一方真迁移计数: " + counts);
        assertEquals(OrderPoolEntry.Status.SHIPPED,
                poolRepository.findById(p.getId()).orElseThrow().getStatus());
        assertEquals(1, messageRepository.findByTenantIdOrderByIdDesc(tid).stream()
                .filter(m -> "ORDER_SHIPPED".equals(m.getMessageType())).count());
    }

    private PlatformOrderRule rule(long tid, long warehouseId, boolean enabled) {
        PlatformOrderRule r = new PlatformOrderRule();
        r.setTenantId(tid);
        r.setCustomerId(1L);
        r.setName("D29规则");
        r.setEnabled(enabled);
        r.setPriority(1);
        r.setDelayHours(2);
        r.setWarehouseId(warehouseId);
        r.setChannelCode("UPS");
        r.setCreatedBy(OP);
        r.setUpdatedBy(OP);
        return ruleRepository.save(r);
    }

    private OrderPoolEntry duePool(long tid, String docNo, long connectionId, long ruleId) {
        OrderPoolEntry p = pool(tid, docNo, connectionId,
                OrderPoolEntry.Status.PENDING_RELEASE, null);
        p.setWarehouseId(null);
        p.setMatchedRuleId(ruleId);
        p.setRuleDueAt(Instant.now().minusSeconds(60));
        return poolRepository.save(p);
    }

    @Test
    void applyDueRules_ruleWarehouseOutOfScope_appliedZeroWithLanding() {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D29-C",
                IntegrationConnection.Status.ACTIVE);
        scope(tid, conn.getId(), 11L);
        // 规则仓 22 不在连接范围（摄入后范围被收窄/规则改仓）
        PlatformOrderRule r = rule(tid, 22L, true);
        OrderPoolEntry p = duePool(tid, "POOL-D29-RULE-OOS", conn.getId(), r.getId());

        var result = poolService.applyDueRules(tid, null, OP);

        assertEquals(0, result.applied(), "规则仓不在连接范围不得应用");
        assertEquals(1, result.skipped());
        OrderPoolEntry after = poolRepository.findById(p.getId()).orElseThrow();
        assertEquals(OrderPoolEntry.Status.PENDING_RELEASE, after.getStatus());
        assertNull(after.getWarehouseId(), "不得分到范围外仓");
        assertNull(after.getMatchedRuleId(), "不符清命中痕");
        assertNull(after.getRuleDueAt(), "不符清到期痕");
        assertNull(after.getRuleAppliedAt());
        assertTrue(exceptionRepository
                        .findByTenantIdAndPoolEntryIdAndStatus(tid, p.getId(),
                                IntegrationExceptionRecord.Status.OPEN).stream()
                        .anyMatch(e -> e.getReason() != null
                                && e.getReason().contains("规则")),
                "规则仓移出范围须有异常落点");
    }

    @Test
    void applyDueRules_concurrentRuns_appliedOnlyOnce() throws Exception {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D29-D",
                IntegrationConnection.Status.ACTIVE);
        scope(tid, conn.getId(), 11L);
        PlatformOrderRule r = rule(tid, 11L, true);
        OrderPoolEntry p = duePool(tid, "POOL-D29-RULE-CONC", conn.getId(), r.getId());

        List<OrderPoolService.RuleApplyResult> results = concurrently(
                () -> poolService.applyDueRules(tid, null, OP),
                () -> poolService.applyDueRules(tid, null, OP));

        assertEquals(1, results.stream().mapToInt(
                OrderPoolService.RuleApplyResult::applied).sum(),
                "并发双跑只一方真落动作计数: " + results);
        OrderPoolEntry after = poolRepository.findById(p.getId()).orElseThrow();
        assertEquals(11L, after.getWarehouseId());
        assertTrue(after.getRuleAppliedAt() != null);
    }

    @Test
    void healthPatrol_concurrentRuns_markAndRaiseOnlyOnce() throws Exception {
        long tid = tenant();
        PlatformConnection c = new PlatformConnection();
        c.setTenantId(tid);
        c.setCustomerId(1L);
        c.setPlatformCode("shopify");
        c.setShopCode("d29-expired.myshopify.com");
        c.setIntegrationConnectionId(910_000L + tid % 1000);
        c.setStatus(PlatformConnection.Status.AUTHORIZED);
        c.setAuthMethod(PlatformConnection.AuthMethod.OAUTH);
        c.setAccessTokenCipher("cipher");
        c.setRefreshTokenCipher("cipher");
        c.setTokenExpiresAt(Instant.now().minus(Duration.ofDays(1)));
        c.setRefreshExpiresAt(Instant.now().minus(Duration.ofHours(1)));
        c.setCreatedBy(OP);
        c.setUpdatedBy(OP);
        c = platformConnectionRepository.save(c);

        List<PlatformHealthService.PatrolResult> results = concurrently(
                () -> healthService.patrol(tid, OP),
                () -> healthService.patrol(tid, OP));

        assertEquals(1, results.stream().mapToInt(
                PlatformHealthService.PatrolResult::markedAuthExpired).sum(),
                "并发巡检只一方真置 AUTH_EXPIRED 计数: " + results);
        assertEquals(1, results.stream().mapToInt(
                PlatformHealthService.PatrolResult::exceptionsRaised).sum(),
                "并发巡检异常只落一条: " + results);
        assertEquals(PlatformConnection.Status.AUTH_EXPIRED,
                platformConnectionRepository.findById(c.getId()).orElseThrow().getStatus());
    }

    @Test
    void connectionApprove_concurrent_onlyOneIssuesCredentials() throws Exception {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D29-E",
                IntegrationConnection.Status.PENDING_REVIEW);

        List<String> outcomes = concurrently(
                () -> approveOutcome(tid, conn.getId()),
                () -> approveOutcome(tid, conn.getId()));

        assertEquals(1, outcomes.stream().filter("OK"::equals).count(),
                "并发双开通只一方签发凭证: " + outcomes);
        assertEquals(IntegrationConnection.Status.ACTIVE,
                connectionRepository.findById(conn.getId()).orElseThrow().getStatus());
    }

    private String approveOutcome(long tid, long connectionId) {
        try {
            connectionService.approve(tid, connectionId, OP);
            return "OK";
        } catch (BizException e) {
            return "REJECTED:" + e.errorCode();
        }
    }

    @Test
    void upsertSkuMapping_concurrentSameSku_singleRowBothSucceed() throws Exception {
        long tid = tenant();
        PlatformConnection c = new PlatformConnection();
        c.setTenantId(tid);
        c.setCustomerId(1L);
        c.setPlatformCode("shopify");
        c.setShopCode("d29-mapping.myshopify.com");
        c.setIntegrationConnectionId(920_000L + tid % 1000);
        c.setStatus(PlatformConnection.Status.AUTHORIZED);
        c.setCreatedBy(OP);
        c.setUpdatedBy(OP);
        c = platformConnectionRepository.save(c);
        long connectionId = c.getId();

        concurrently(
                () -> platformConnectionService.upsertSkuMapping(tid, connectionId,
                        "SKU-D29", null, null, null, null, OP).getId(),
                () -> platformConnectionService.upsertSkuMapping(tid, connectionId,
                        "SKU-D29", null, null, null, null, OP).getId());

        assertEquals(1, skuMappingRepository
                .findByTenantIdAndPlatformConnectionId(tid, connectionId).size(),
                "并发同 SKU upsert 串行化只落一行");
    }
}
