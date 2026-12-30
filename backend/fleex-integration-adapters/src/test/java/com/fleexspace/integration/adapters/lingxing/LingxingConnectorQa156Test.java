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
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** QA156 黑盒：D-155-01 sink 抛错隔离 + D-155-02 币种不一致判 mismatched（只经公开 API）。 */
class LingxingConnectorQa156Test {

    private static final Instant START = Instant.parse("2026-12-30T00:00:00Z");
    private static final Instant END = Instant.parse("2026-12-30T00:30:00Z");

    private ConnectionTarget target(long id, LingxingTransport t,
                                    List<String> pushed, Consumer<String> sink) {
        return new ConnectionTarget(id, 1000 + id,
                () -> Optional.of(new LingxingCredentials("key-" + id, "secret-" + id)),
                t, () -> 1_700_000_000L,
                cmd -> { pushed.add(id + ":" + cmd.businessIdentityKey()); return false; },
                sink);
    }

    private LingxingTransport failing() {
        return (url, headers, body) -> {
            throw new LingxingTransport.LingxingApiException("领星 API 错误 code=503 message=down");
        };
    }

    @Test
    void brokenSinkOnEveryConnectionStillRunsAll() {
        List<String> pushed = new ArrayList<>();
        Consumer<String> broken = msg -> { throw new IllegalStateException("sink down"); };
        var results = new LingxingMultiSyncService(
                new LingxingSyncService.Config(true, "https://api.xlwms.com", 100, 50))
                .runAll(List.of(target(1, failing(), pushed, broken),
                        target(2, failing(), pushed, broken),
                        target(3, new SimulatedLingxingTransport(), pushed, broken)), START, END);
        assertEquals(3, results.size(), "每连接 sink 都坏也不得中断 runAll");
        assertFalse(results.get(0).succeeded());
        assertFalse(results.get(1).succeeded());
        assertTrue(results.get(2).succeeded());
        assertNotNull(results.get(0).sinkFailure());
        assertNotNull(results.get(1).sinkFailure());
        assertEquals(2, pushed.size());
    }

    @Test
    void multipleSinkFailuresAggregatedInResult() {
        // 满页截断 + 拒绝行多次落 sink 且 sink 每次抛错：失败应聚合登记而非只留一条/穿透
        List<String> pushed = new ArrayList<>();
        AtomicInteger sinkCalls = new AtomicInteger();
        Consumer<String> broken = msg -> {
            sinkCalls.incrementAndGet();
            throw new IllegalStateException("sink down " + sinkCalls.get());
        };
        var capConfig = new LingxingSyncService.Config(true, "https://api.xlwms.com", 2, 1);
        var results = new LingxingMultiSyncService(capConfig).runAll(List.of(
                target(1, new SimulatedLingxingTransport(), pushed, broken),
                target(2, new SimulatedLingxingTransport(), pushed, new ArrayList<String>()::add)),
                START, END);
        assertTrue(results.get(1).succeeded(), "后续连接照常");
        if (sinkCalls.get() > 1) {
            assertTrue(results.get(0).sinkFailure().contains("sink down 1")
                    && results.get(0).sinkFailure().contains("sink down " + sinkCalls.get()),
                    "多次 sink 失败须聚合登记: " + results.get(0).sinkFailure());
        } else {
            assertNotNull(results.get(0).sinkFailure());
        }
    }

    @Test
    void mixedCurrencyMismatchesEvenWhenLocalMissing() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-X", null, "FREIGHT",
                        new BigDecimal("10.00"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-X", null, "HANDLING",
                        new BigDecimal("2.50"), "EUR"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.empty(), ex::add);
        assertEquals(0, r.matched());
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "币种不一致只落一条，不再叠加本地无计费异常");
        assertTrue(ex.get(0).contains("币种不一致"));
    }

}
