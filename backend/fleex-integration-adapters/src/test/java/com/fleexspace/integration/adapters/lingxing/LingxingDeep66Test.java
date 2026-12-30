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
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 深挖六十六轮：QA155 两缺陷修复。
 * D-155-01 exceptionSink 本身抛错不得穿透 runAll 阻断后续连接，
 * sink 失败隔离并登记在连接结果；D-155-02 同单费用行币种不一致
 * 直接判 mismatched，不跨币种求和与本地比较。
 */
class LingxingDeep66Test {

    private static final Instant START = Instant.parse("2026-12-30T00:00:00Z");
    private static final Instant END = Instant.parse("2026-12-30T00:30:00Z");

    private LingxingSyncService.Config config() {
        return new LingxingSyncService.Config(true, "https://api.xlwms.com", 100, 50);
    }

    private ConnectionTarget target(long connId, LingxingTransport transport,
                                    List<String> pushed, Consumer<String> sink) {
        return new ConnectionTarget(connId, 1000 + connId,
                () -> Optional.of(new LingxingCredentials("key-" + connId, "secret-" + connId)),
                transport, () -> 1_700_000_000L,
                cmd -> { pushed.add(connId + ":" + cmd.businessIdentityKey()); return false; },
                sink);
    }

    @Test
    void exceptionSinkFailureDoesNotBlockSubsequentConnections() {
        List<String> pushed = new ArrayList<>();
        List<String> ex3 = new ArrayList<>();
        LingxingTransport failing = (url, headers, body) -> {
            throw new LingxingTransport.LingxingApiException("领星 API 错误 code=500 message=down");
        };
        Consumer<String> brokenSink = msg -> { throw new IllegalStateException("int_exception 写库失败"); };
        var results = new LingxingMultiSyncService(config()).runAll(List.of(
                target(1, new SimulatedLingxingTransport(), pushed, new ArrayList<String>()::add),
                target(2, failing, pushed, brokenSink),
                target(3, new SimulatedLingxingTransport(), pushed, ex3::add)), START, END);
        assertEquals(3, results.size());
        assertTrue(results.get(0).succeeded());
        assertFalse(results.get(1).succeeded());
        assertTrue(results.get(2).succeeded(), "sink 抛错不得阻断后续连接");
        assertEquals(4, pushed.size(), "连接1+3 各入池2单");
        assertNotNull(results.get(1).sinkFailure(), "sink 失败须登记在连接结果");
        assertTrue(results.get(1).sinkFailure().contains("int_exception 写库失败"));
        assertNull(results.get(0).sinkFailure());
        assertNull(results.get(2).sinkFailure());
    }

    @Test
    void sinkFailureOnRejectionLandingDoesNotFailConnectionOrBlockOthers() {
        // 页上限截断落 sink 时 sink 抛错（pageSize=2 模拟器满页）：
        // 连接本身不判失败、后续连接照常，sink 失败登记。
        List<String> pushed = new ArrayList<>();
        Consumer<String> brokenSink = msg -> { throw new IllegalStateException("sink down"); };
        var capConfig = new LingxingSyncService.Config(true, "https://api.xlwms.com", 2, 1);
        var results = new LingxingMultiSyncService(capConfig).runAll(List.of(
                target(1, new SimulatedLingxingTransport(), pushed, brokenSink),
                target(2, new SimulatedLingxingTransport(), pushed, new ArrayList<String>()::add)),
                START, END);
        assertEquals(2, results.size());
        assertTrue(results.get(1).succeeded());
        assertNotNull(results.get(0).sinkFailure(), "拒绝落点 sink 失败须登记不穿透");
    }

    @Test
    void mixedCurrencyFeeRowsMismatchWithoutCrossCurrencySum() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                        new BigDecimal("10.00"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-1", null, "HANDLING",
                        new BigDecimal("2.50"), "EUR"));
        // 本地 USD 12.50 恰等于跨币种误求和，旧口径会误判 matched
        Map<String, LocalFee> local = Map.of("OBS-1", new LocalFee(new BigDecimal("12.50"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(1, result.ordersCompared());
        assertEquals(0, result.matched(), "币种不一致不得跨币种求和判 matched");
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "币种不一致只落一条异常");
        assertTrue(exceptions.get(0).contains("币种不一致"));
    }

    @Test
    void mixedCurrencyOrderDoesNotPoisonOtherOrders() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                        new BigDecimal("10.00"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-1", null, "HANDLING",
                        new BigDecimal("2.50"), "EUR"),
                new LingxingOmsClient.LingxingFee("OBS-1", null, "SURCHARGE",
                        new BigDecimal("1.00"), "GBP"),
                new LingxingOmsClient.LingxingFee("OBS-2", null, "FREIGHT",
                        new BigDecimal("8.00"), "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("13.50"), "USD"),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(2, result.ordersCompared());
        assertEquals(1, result.matched(), "同币种单照常 matched");
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "三币种同单仍只落一条币种不一致异常");
    }
}
