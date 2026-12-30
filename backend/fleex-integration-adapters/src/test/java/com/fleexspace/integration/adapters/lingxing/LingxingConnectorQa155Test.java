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

import static org.junit.jupiter.api.Assertions.*;

/** QA155 黑盒：多连接失败隔离 + 费用差异落异常队列（只经公开 API）。 */
class LingxingConnectorQa155Test {

    private static final Instant START = Instant.parse("2026-12-30T00:00:00Z");
    private static final Instant END = Instant.parse("2026-12-30T00:30:00Z");

    private ConnectionTarget target(long id, LingxingTransport t,
                                    List<String> pushed, List<String> ex) {
        return new ConnectionTarget(id, 1000 + id,
                () -> Optional.of(new LingxingCredentials("key-" + id, "secret-" + id)),
                t, () -> 1_700_000_000L,
                cmd -> { pushed.add(id + ":" + cmd.businessIdentityKey()); return false; },
                ex::add);
    }

    private LingxingTransport failing() {
        return (url, headers, body) -> {
            throw new LingxingTransport.LingxingApiException("领星 API 错误 code=503 message=down");
        };
    }

    @Test
    void firstConnectionFailureDoesNotBlockRest() {
        List<String> pushed = new ArrayList<>();
        List<String> ex1 = new ArrayList<>(), ex2 = new ArrayList<>();
        var results = new LingxingMultiSyncService(
                new LingxingSyncService.Config(true, "https://api.xlwms.com", 100, 50))
                .runAll(List.of(target(1, failing(), pushed, ex1),
                        target(2, new SimulatedLingxingTransport(), pushed, ex2)), START, END);
        assertFalse(results.get(0).succeeded());
        assertTrue(results.get(1).succeeded());
        assertEquals(1, ex1.size());
        assertTrue(ex2.isEmpty());
        assertEquals(2, pushed.size());
    }

    @Test
    void allConnectionsFailEachLandsInOwnQueue() {
        List<String> pushed = new ArrayList<>();
        List<String> ex1 = new ArrayList<>(), ex2 = new ArrayList<>(), ex3 = new ArrayList<>();
        var results = new LingxingMultiSyncService(
                new LingxingSyncService.Config(true, "https://api.xlwms.com", 100, 50))
                .runAll(List.of(target(1, failing(), pushed, ex1),
                        target(2, failing(), pushed, ex2),
                        target(3, failing(), pushed, ex3)), START, END);
        assertEquals(3, results.size());
        assertTrue(results.stream().noneMatch(r -> r.succeeded()));
        assertEquals(1, ex1.size()); assertEquals(1, ex2.size()); assertEquals(1, ex3.size());
        assertTrue(ex1.get(0).contains("连接 1") && ex3.get(0).contains("连接 3"));
        assertTrue(pushed.isEmpty());
    }

    @Test
    void feeToleranceBoundaryEqualMatchesJustOverMismatches() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-A", null, "FREIGHT",
                        new BigDecimal("10.01"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-B", null, "FREIGHT",
                        new BigDecimal("10.011"), "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-A", new LocalFee(new BigDecimal("10.00"), "USD"),
                "OBS-B", new LocalFee(new BigDecimal("10.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(1, r.matched());
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size());
        assertTrue(ex.get(0).contains("OBS-B"));
    }

    @Test
    void everyMismatchedOrderLandsOwnException() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                        new BigDecimal("20.00"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-2", null, "FREIGHT",
                        new BigDecimal("30.00"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-3", null, "FREIGHT",
                        new BigDecimal("5.00"), "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("10.00"), "USD"),
                "OBS-2", new LocalFee(new BigDecimal("10.00"), "USD"),
                "OBS-3", new LocalFee(new BigDecimal("5.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(3, r.ordersCompared());
        assertEquals(1, r.matched());
        assertEquals(2, r.mismatched());
        assertEquals(2, ex.size(), "每张差异单各自落异常，不合并吞掉");
    }
}
