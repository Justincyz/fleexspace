package com.fleexspace.app;

import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationConnectionWarehouse;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformLocationMapping;
import com.fleexspace.integration.domain.PlatformOrderRule;
import com.fleexspace.integration.domain.PlatformSkuMapping;
import com.fleexspace.integration.repo.ForecastPoolEntryRepository;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.repo.IntegrationConnectionWarehouseRepository;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.repo.PlatformLocationMappingRepository;
import com.fleexspace.integration.repo.PlatformOrderRuleRepository;
import com.fleexspace.integration.repo.PlatformSkuMappingRepository;
import com.fleexspace.integration.service.ForecastPoolService;
import com.fleexspace.integration.service.IntegrationOutboxService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.integration.service.PlatformInventoryAutoPushService;
import com.fleexspace.inventory.service.InventoryChangedEvent;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖三十一轮·平台认领整包（§150 登记接续）：库存回写/outbox 回调
 * lease-CAS 认领（同 §148 口径，并发只一方真发送/真入队合并）、
 * 双通道摄入并发撞唯一约束回 DUPLICATE 回执（非 500）、延时规则
 * 到期按摄入 MatchContext 快照复检现行条件（条件漂移清痕+落点）、
 * 跨客户同店 DB 唯一（迁移草案实体口径）。TDD 先红后绿。
 */
class DeepSweep31PlatformTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d31-op";
    static final AtomicInteger CALLBACK_SENDS = new AtomicInteger();

    @TestConfiguration
    static class StubTransportConfig {
        @Bean
        @Primary
        IntegrationOutboxService.CallbackTransport stubTransport() {
            return (url, headers, body) -> {
                CALLBACK_SENDS.incrementAndGet();
                try {
                    Thread.sleep(400);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 200;
            };
        }
    }

    @Autowired IntegrationOutboxService outboxService;
    @Autowired PlatformInventoryAutoPushService inventoryPushService;
    @Autowired OrderPoolService poolService;
    @Autowired ForecastPoolService forecastService;
    @Autowired IntegrationConnectionRepository connectionRepository;
    @Autowired IntegrationConnectionWarehouseRepository scopeRepository;
    @Autowired IntegrationMessageRepository messageRepository;
    @Autowired IntegrationExceptionRepository exceptionRepository;
    @Autowired OrderPoolEntryRepository poolRepository;
    @Autowired ForecastPoolEntryRepository forecastRepository;
    @Autowired PlatformConnectionRepository platformConnectionRepository;
    @Autowired PlatformSkuMappingRepository skuMappingRepository;
    @Autowired PlatformLocationMappingRepository locationMappingRepository;
    @Autowired PlatformOrderRuleRepository ruleRepository;
    @Autowired WarehouseRepository warehouseRepository;

    private long tenant() {
        return 990_310_000L + SEQ.incrementAndGet();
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

    private IntegrationConnection connection(long tid, String source, String callbackUrl) {
        IntegrationConnection c = new IntegrationConnection();
        c.setTenantId(tid);
        c.setCustomerId(1L);
        c.setSourceSystemCode(source);
        c.setStatus(IntegrationConnection.Status.ACTIVE);
        c.setCallbackUrl(callbackUrl);
        c.setApprovedBy(OP);
        c.setCreatedBy(OP);
        c.setUpdatedBy(OP);
        return connectionRepository.save(c);
    }

    private Warehouse warehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code);
        w.setCurrency("USD");
        w.setTimezone("UTC");
        w.setCreatedBy(OP);
        w.setUpdatedBy(OP);
        return warehouseRepository.save(w);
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
    void outbox_concurrentDispatchOne_sendsOnce() throws Exception {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D31-A", "https://example.invalid/cb");
        IntegrationMessage msg = new IntegrationMessage();
        msg.setTenantId(tid);
        msg.setDirection(IntegrationMessage.Direction.OUTBOUND);
        msg.setConnectionId(conn.getId());
        msg.setMessageType("ORDER_ACCEPTED_TO_POOL");
        msg.setDedupKey("D31-OUTBOX-1");
        msg.setExternalRef("EXT-D31-1");
        msg.setPayloadJson("{\"event\":\"ORDER_ACCEPTED_TO_POOL\"}");
        msg.setStatus(IntegrationMessage.Status.PENDING);
        msg.setNextRetryAt(Instant.now().minusSeconds(1));
        msg.setCreatedBy(OP);
        msg.setUpdatedBy(OP);
        msg = messageRepository.save(msg);
        long messageId = msg.getId();
        CALLBACK_SENDS.set(0);

        List<String> outcomes = concurrently(
                () -> outboxService.dispatchOne(tid, messageId, OP),
                () -> outboxService.dispatchOne(tid, messageId, OP));

        assertEquals(1, CALLBACK_SENDS.get(), "并发双冲刷只真发送一次: " + outcomes);
        assertEquals(1, outcomes.stream().filter("SENT"::equals).count(),
                "只一方回 SENT: " + outcomes);
        IntegrationMessage after = messageRepository.findById(messageId).orElseThrow();
        assertEquals(IntegrationMessage.Status.SENT, after.getStatus());
        assertEquals(1, after.getAttempts(), "attempts 只计真尝试一次");
    }

    @Test
    void inventoryPush_concurrentEnqueueMerge_singlePending() throws Exception {
        long tid = tenant();
        PlatformConnection conn = new PlatformConnection();
        conn.setTenantId(tid);
        conn.setCustomerId(1L);
        conn.setPlatformCode("shopify");
        conn.setShopCode("d31-merge.myshopify.com");
        conn.setIntegrationConnectionId(930_000L + tid % 1000);
        conn.setStatus(PlatformConnection.Status.AUTHORIZED);
        conn.setInventorySyncEnabled(true);
        conn.setCreatedBy(OP);
        conn.setUpdatedBy(OP);
        conn = platformConnectionRepository.save(conn);
        PlatformSkuMapping sku = new PlatformSkuMapping();
        sku.setTenantId(tid);
        sku.setPlatformConnectionId(conn.getId());
        sku.setPlatformSku("SKU-D31");
        sku.setProductId(7L);
        sku.setCreatedBy(OP);
        sku.setUpdatedBy(OP);
        skuMappingRepository.save(sku);
        PlatformLocationMapping loc = new PlatformLocationMapping();
        loc.setTenantId(tid);
        loc.setPlatformConnectionId(conn.getId());
        loc.setPlatformLocationId("loc-d31");
        loc.setWarehouseId(11L);
        loc.setCreatedBy(OP);
        loc.setUpdatedBy(OP);
        locationMappingRepository.save(loc);
        InventoryChangedEvent event = new InventoryChangedEvent(tid, 1L, 11L, 7L, OP);

        concurrently(() -> inventoryPushService.enqueueForChange(event),
                () -> inventoryPushService.enqueueForChange(event));

        long pending = messageRepository.findByTenantIdOrderByIdDesc(tid).stream()
                .filter(m -> PlatformInventoryAutoPushService.MESSAGE_TYPE
                        .equals(m.getMessageType())
                        && m.getStatus() == IntegrationMessage.Status.PENDING)
                .count();
        assertEquals(1, pending, "并发库存变动防抖合并只落一条 PENDING");
    }

    @Test
    void orderPool_concurrentDualChannelPush_duplicateReceiptNot500() throws Exception {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D31-B", null);
        Warehouse w = warehouse(tid, "WHD31B");
        scope(tid, conn.getId(), w.getId());
        var cmd = new OrderPoolService.PushOrderCommand(
                "EXT-D31-DUP", "ID-D31-DUP", null, null, w.getCode(), "UPS",
                "Receiver", "US", "CA", "LA", "1 Main St", "90001",
                new BigDecimal("10.00"), "USD",
                List.of(new OrderPoolService.PushLine("SKU-D31-UNKNOWN", 1,
                        null, null, null, null, null, null)));
        String raw = "{\"externalOrderNo\":\"EXT-D31-DUP\"}";

        List<OrderPoolService.PushReceipt> receipts = concurrently(
                () -> poolService.push(conn, cmd, raw),
                () -> poolService.push(conn, cmd, raw));

        Set<String> outcomes = receipts.stream()
                .map(OrderPoolService.PushReceipt::outcome).collect(Collectors.toSet());
        assertTrue(outcomes.contains("DUPLICATE"),
                "双通道并发后到者回 DUPLICATE 回执非 500: " + receipts);
        assertEquals(1, poolRepository.findByTenantIdOrderByIdDesc(tid).size(),
                "只落一条池单");
        assertEquals(receipts.get(0).poolDocNo(), receipts.get(1).poolDocNo(),
                "两回执同池单号");
    }

    @Test
    void forecastPool_concurrentDualChannelPush_duplicateReceiptNot500() throws Exception {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D31-C", null);
        Warehouse w = warehouse(tid, "WHD31C");
        scope(tid, conn.getId(), w.getId());
        var cmd = new ForecastPoolService.InboundForecastCommand(
                "FC-D31-DUP", "ID-FC-D31-DUP", w.getCode(), "TRK-D31",
                null, null,
                List.of(new OrderPoolService.PushLine("SKU-D31-UNKNOWN", 1,
                        null, null, null, null, null, null)), null);
        String raw = "{\"externalForecastNo\":\"FC-D31-DUP\"}";

        List<ForecastPoolService.ForecastReceipt> receipts = concurrently(
                () -> forecastService.pushInbound(conn, cmd, raw),
                () -> forecastService.pushInbound(conn, cmd, raw));

        Set<String> outcomes = receipts.stream()
                .map(ForecastPoolService.ForecastReceipt::outcome).collect(Collectors.toSet());
        assertTrue(outcomes.contains("DUPLICATE"),
                "预报双通道并发后到者回 DUPLICATE 回执非 500: " + receipts);
        assertEquals(1, forecastRepository.findByTenantIdOrderByIdDesc(tid).size(),
                "只落一条预报池单");
    }

    private PlatformOrderRule rule(long tid, long warehouseId, String conditionsJson) {
        PlatformOrderRule r = new PlatformOrderRule();
        r.setTenantId(tid);
        r.setCustomerId(1L);
        r.setName("D31规则");
        r.setEnabled(true);
        r.setPriority(1);
        r.setDelayHours(2);
        r.setWarehouseId(warehouseId);
        r.setChannelCode("UPS");
        r.setConditionsJson(conditionsJson);
        r.setCreatedBy(OP);
        r.setUpdatedBy(OP);
        return ruleRepository.save(r);
    }

    private OrderPoolEntry duePoolWithSnapshot(long tid, String docNo, long connectionId,
                                               long ruleId) {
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
                + "\"storeCode\":\"d31.myshopify.com\",\"recipientCountry\":\"US\","
                + "\"recipientState\":\"CA\",\"recipientCity\":\"LA\","
                + "\"recipientZip\":\"90001\",\"skus\":[\"SKU-D31\"],"
                + "\"estimatedWeightKg\":1.5,\"trackingNo\":null,\"orderTags\":[],"
                + "\"platformCarrierCode\":null,\"platformWarehouseCode\":null}");
        p.setCreatedBy(OP);
        p.setUpdatedBy(OP);
        return poolRepository.save(p);
    }

    @Test
    void applyDueRules_conditionDriftedFromSnapshot_skippedWithLanding() {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D31-D", null);
        scope(tid, conn.getId(), 11L);
        // 摄入时命中 US 条件，摄入后规则条件被改成只收 DE——到期复检快照不符
        PlatformOrderRule r = rule(tid, 11L,
                "{\"recipientCountries\":[\"DE\"]}");
        OrderPoolEntry p = duePoolWithSnapshot(tid, "POOL-D31-DRIFT", conn.getId(), r.getId());

        var result = poolService.applyDueRules(tid, null, OP);

        assertEquals(0, result.applied(), "条件漂移后快照不符现行条件不得应用");
        assertEquals(1, result.skipped());
        OrderPoolEntry after = poolRepository.findById(p.getId()).orElseThrow();
        assertNull(after.getWarehouseId(), "不得按漂移规则分仓");
        assertNull(after.getMatchedRuleId(), "不符清命中痕");
        assertNull(after.getRuleAppliedAt());
        assertTrue(exceptionRepository
                        .findByTenantIdAndPoolEntryIdAndStatus(tid, p.getId(),
                                IntegrationExceptionRecord.Status.OPEN).stream()
                        .anyMatch(e -> e.getReason() != null
                                && e.getReason().contains("条件")),
                "条件漂移跳过须有异常落点");
    }

    @Test
    void applyDueRules_snapshotStillMatches_applied() {
        long tid = tenant();
        IntegrationConnection conn = connection(tid, "ERP-D31-E", null);
        scope(tid, conn.getId(), 11L);
        PlatformOrderRule r = rule(tid, 11L,
                "{\"recipientCountries\":[\"US\"]}");
        OrderPoolEntry p = duePoolWithSnapshot(tid, "POOL-D31-MATCH", conn.getId(), r.getId());

        var result = poolService.applyDueRules(tid, null, OP);

        assertEquals(1, result.applied(), "快照仍符现行条件照常应用");
        assertEquals(11L, poolRepository.findById(p.getId()).orElseThrow().getWarehouseId());
    }

    @Test
    void platformConnection_crossCustomerSameShop_dbUnique() {
        long tid = tenant();
        PlatformConnection a = new PlatformConnection();
        a.setTenantId(tid);
        a.setCustomerId(1L);
        a.setPlatformCode("shopify");
        a.setShopCode("d31-same.myshopify.com");
        a.setCreatedBy(OP);
        a.setUpdatedBy(OP);
        platformConnectionRepository.saveAndFlush(a);
        PlatformConnection b = new PlatformConnection();
        b.setTenantId(tid);
        b.setCustomerId(2L);
        b.setPlatformCode("shopify");
        b.setShopCode("d31-same.myshopify.com");
        b.setCreatedBy(OP);
        b.setUpdatedBy(OP);

        assertThrows(DataIntegrityViolationException.class,
                () -> platformConnectionRepository.saveAndFlush(b),
                "跨客户同店 DB 唯一兜底（webhook/OAuth 全局路由防串店）");
    }
}
