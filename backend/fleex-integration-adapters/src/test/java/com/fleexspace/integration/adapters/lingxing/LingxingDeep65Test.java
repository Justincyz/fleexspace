package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.adapters.lingxing.LingxingFeeReconciliationService.LocalFee;
import com.fleexspace.integration.adapters.lingxing.LingxingMultiSyncService.ConnectionTarget;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 深挖六十五轮：领星多客户逐连接同步 + 费用同单对照骨架。
 * 多连接：全部 LINGXING 连接逐个跑、单连接失败隔离不阻断其余、
 * 失败落该连接异常队列；费用：拉取映射、按单聚合与本系统计费
 * 对照，差异超容差/本地缺失/币种不符落异常队列，绝不静默。
 * 模拟器报文，不接真实账号。
 */
class LingxingDeep65Test {

    private static final Instant START = Instant.parse("2026-12-30T00:00:00Z");
    private static final Instant END = Instant.parse("2026-12-30T00:30:00Z");

    private LingxingSyncService.Config config() {
        return new LingxingSyncService.Config(true, "https://api.xlwms.com", 100, 50);
    }

    private ConnectionTarget target(long connId, LingxingTransport transport,
                                    List<String> pushed, List<String> exceptions) {
        return new ConnectionTarget(connId, 1000 + connId,
                () -> Optional.of(new LingxingCredentials("key-" + connId, "secret-" + connId)),
                transport, () -> 1_700_000_000L,
                cmd -> { pushed.add(connId + ":" + cmd.businessIdentityKey()); return false; },
                exceptions::add);
    }

    @Test
    void multiConnectionSyncRunsEveryConnectionNotJustFirst() {
        List<String> pushed = new ArrayList<>();
        List<String> exceptions = new ArrayList<>();
        var service = new LingxingMultiSyncService(config());
        var results = service.runAll(List.of(
                target(1, new SimulatedLingxingTransport(), pushed, exceptions),
                target(2, new SimulatedLingxingTransport(), pushed, exceptions),
                target(3, new SimulatedLingxingTransport(), pushed, exceptions)), START, END);
        assertEquals(3, results.size());
        assertTrue(results.stream().allMatch(r -> r.succeeded()
                && r.result().outcome() == LingxingSyncService.Outcome.COMPLETED));
        // 每连接各入池模拟器 2 单，互不串扰
        assertEquals(6, pushed.size());
        assertEquals(2, pushed.stream().filter(p -> p.startsWith("1:")).count());
        assertEquals(2, pushed.stream().filter(p -> p.startsWith("3:")).count());
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void oneConnectionFailureIsIsolatedAndLandsInItsExceptionQueue() {
        List<String> pushed = new ArrayList<>();
        List<String> ex1 = new ArrayList<>(), ex2 = new ArrayList<>(), ex3 = new ArrayList<>();
        LingxingTransport failing = (url, headers, body) -> {
            throw new LingxingTransport.LingxingApiException("领星 API 错误 code=500 message=down");
        };
        var service = new LingxingMultiSyncService(config());
        var results = service.runAll(List.of(
                target(1, new SimulatedLingxingTransport(), pushed, ex1),
                target(2, failing, pushed, ex2),
                target(3, new SimulatedLingxingTransport(), pushed, ex3)), START, END);
        assertEquals(3, results.size());
        assertTrue(results.get(0).succeeded());
        assertFalse(results.get(1).succeeded());
        assertTrue(results.get(2).succeeded(), "失败连接不得阻断后续连接");
        assertEquals(4, pushed.size());
        assertEquals(1, ex2.size(), "失败须落该连接异常队列");
        assertTrue(ex2.get(0).contains("连接 2"));
        assertTrue(ex1.isEmpty() && ex3.isEmpty());
    }

    @Test
    void connectionWithoutCredentialsSkipsExplicitlyOthersContinue() {
        List<String> pushed = new ArrayList<>();
        List<String> exceptions = new ArrayList<>();
        var noCred = new ConnectionTarget(9, 1009, Optional::empty,
                new SimulatedLingxingTransport(), () -> 1_700_000_000L,
                cmd -> false, exceptions::add);
        var results = new LingxingMultiSyncService(config()).runAll(List.of(
                noCred, target(1, new SimulatedLingxingTransport(), pushed, exceptions)),
                START, END);
        assertEquals(LingxingSyncService.Outcome.SKIPPED_NO_CREDENTIALS,
                results.get(0).result().outcome());
        assertTrue(results.get(1).succeeded());
        assertEquals(2, pushed.size());
    }

    @Test
    void feePageMapsAndRejectsRowsWithoutIdentityOrAmount() {
        var client = new LingxingOmsClient(new SimulatedLingxingTransport(),
                "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(2, page.fees().size());
        assertEquals("OBS-DUMMY-1", page.fees().get(0).outboundOrderNo());
        assertEquals(0, new BigDecimal("12.50").compareTo(page.fees().get(0).amount()));
        assertEquals("USD", page.fees().get(0).currency());
        assertEquals(1, page.rejections().size(), "无单号费用行须明示拒绝");
    }

    @Test
    void reconciliationAggregatesPerOrderAndFlagsDiffBeyondTolerance() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-1", "REF-1", "FREIGHT",
                        new BigDecimal("10.00"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-1", "REF-1", "HANDLING",
                        new BigDecimal("2.50"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-2", "REF-2", "FREIGHT",
                        new BigDecimal("8.00"), "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("12.50"), "USD"),
                "OBS-2", new LocalFee(new BigDecimal("7.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(2, result.ordersCompared());
        assertEquals(1, result.matched());
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("OBS-2"));
        assertTrue(exceptions.get(0).contains("差异"));
    }

    @Test
    void reconciliationFlagsMissingLocalAndCurrencyMismatchNeverSilent() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-9", null, "FREIGHT",
                        new BigDecimal("5.00"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-8", null, "FREIGHT",
                        new BigDecimal("5.00"), "EUR"));
        Map<String, LocalFee> local = Map.of(
                "OBS-8", new LocalFee(new BigDecimal("5.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(0, result.matched());
        assertEquals(2, result.mismatched());
        assertEquals(2, exceptions.size());
        assertTrue(exceptions.stream().anyMatch(e -> e.contains("OBS-9") && e.contains("无对应计费")));
        assertTrue(exceptions.stream().anyMatch(e -> e.contains("OBS-8") && e.contains("币种")));
    }

    @Test
    void reconciliationWithinToleranceMatchesWithoutException() {
        List<String> exceptions = new ArrayList<>();
        AtomicInteger lookups = new AtomicInteger();
        var fees = List.of(new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                new BigDecimal("10.005"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookups.incrementAndGet();
                    return Optional.of(new LocalFee(new BigDecimal("10.00"), "USD"));
                }, exceptions::add);
        assertEquals(1, result.matched());
        assertTrue(exceptions.isEmpty());
        assertEquals(1, lookups.get());
    }
}
