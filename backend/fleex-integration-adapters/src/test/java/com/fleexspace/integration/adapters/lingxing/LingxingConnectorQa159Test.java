package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.adapters.lingxing.LingxingFeeReconciliationService.LocalFee;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** QA159 黑盒：D-158-01 本地总额缺失/对照层 null 面修复核验（只经公开 API）。 */
class LingxingConnectorQa159Test {

    private LingxingOmsClient.LingxingFee fee(String no, String amount, String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                amount == null ? null : new BigDecimal(amount), currency);
    }

    private LingxingFeeReconciliationService svc() {
        return new LingxingFeeReconciliationService(new BigDecimal("0.01"));
    }

    @Test
    void localNullTotalMismatchedAndBatchContinues() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", "USD"), fee("OBS-2", "8.00", "USD"),
                fee("OBS-3", "5.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(null, "USD"),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"),
                "OBS-3", new LocalFee(new BigDecimal("9.00"), "USD"));
        var r = svc().reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(3, r.ordersCompared());
        assertEquals(1, r.matched(), "本地总额缺失单不得中断整批（D-158-01）");
        assertEquals(2, r.mismatched());
        assertEquals(0, r.sinkFailures());
        assertEquals(2, ex.size());
        assertTrue(ex.stream().anyMatch(m -> m.contains("OBS-1") && m.contains("总额缺失")));
    }

    @Test
    void nullSurfacesEachLandException() {
        List<String> ex = new ArrayList<>();
        var r0 = svc().reconcile(null, no -> Optional.empty(), ex::add);
        assertEquals(0, r0.ordersCompared());
        assertEquals(1, ex.size(), "费用列表 null 明示落异常");

        ex.clear();
        var fees = Arrays.asList(null, fee(null, "1.00", "USD"), fee("  ", "1.00", "USD"),
                fee("OBS-1", null, "USD"), fee("OBS-1", "10.00", "USD"),
                fee("OBS-2", "8.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("10.00"), "USD"),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"));
        var r = svc().reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(1, r.matched(), "仅 OBS-2 正常对照");
        assertEquals(4, r.mismatched(), "3 孤儿行 + OBS-1 金额缺失整单 mismatched");
        assertEquals(5, r.ordersCompared());
        assertTrue(ex.stream().anyMatch(m -> m.contains("OBS-1") && m.contains("金额缺失")),
                "同单部分行金额缺失不部分求和误判 matched");
    }

    @Test
    void lookupFailuresPerOrderIsolated() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", "USD"), fee("OBS-2", "8.00", "USD"),
                fee("OBS-3", "5.00", "USD"), fee("OBS-4", "3.00", "USD"));
        var r = svc().reconcile(fees, no -> switch (no) {
            case "OBS-1" -> throw new IllegalStateException("db down");
            case "OBS-2" -> null;
            case "OBS-3" -> Optional.empty();
            default -> Optional.of(new LocalFee(new BigDecimal("3.00"), "USD"));
        }, ex::add);
        assertEquals(1, r.matched());
        assertEquals(3, r.mismatched(), "查口抛错/返回 null/无计费各判 mismatched 不中断");
        assertEquals(3, ex.size());
        assertTrue(ex.stream().anyMatch(m -> m.contains("OBS-1") && m.contains("查口失败")));
    }

    @Test
    void sinkMissingOrThrowingDoesNotCrash() {
        var fees = List.of(fee("OBS-1", "10.00", "USD"), fee("OBS-2", "8.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("99.00"), "USD"),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"));
        var r1 = svc().reconcile(fees, no -> Optional.ofNullable(local.get(no)), null);
        assertEquals(1, r1.matched());
        assertEquals(1, r1.mismatched());
        assertEquals(0, r1.sinkFailures(), "落点缺失不崩不计数");

        var r2 = svc().reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                msg -> { throw new IllegalStateException("sink down"); });
        assertEquals(1, r2.matched(), "落点抛错隔离不中断整批");
        assertEquals(1, r2.mismatched());
        assertEquals(1, r2.sinkFailures(), "落点失败计数供调用方告警补落");
    }
}
