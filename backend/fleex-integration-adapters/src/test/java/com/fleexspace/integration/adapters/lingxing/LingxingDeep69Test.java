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

/**
 * 深挖六十九轮：QA158 缺陷 D-158-01 修复。
 * 本地计费总额 null 不得抛 NPE 中断整批：判 mismatched 落异常，
 * 其余单照常对照。对照层其余 null 输入面同口径扫一遍：
 * 费用行金额/单号缺失、空行、费用列表 null、本地查口返回
 * null Optional / 查口本身 null / 异常落点 null，均不整批崩、
 * 不静默 matched。
 */
class LingxingDeep69Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount, String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                amount == null ? null : new BigDecimal(amount), currency);
    }

    @Test
    void nullLocalTotalMismatchesAndBatchContinues() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", "USD"), fee("OBS-2", "8.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(null, "USD"),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"));
        var result = assertDoesNotThrow(() ->
                new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                        .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add));
        assertEquals(2, result.ordersCompared());
        assertEquals(1, result.matched(), "总额齐全单照常 matched，整批不中断");
        assertEquals(1, result.mismatched(), "本地总额缺失判 mismatched");
        assertEquals(1, exceptions.size(), "本地总额缺失只落一条异常");
        assertTrue(exceptions.get(0).contains("OBS-1") && exceptions.get(0).contains("总额缺失"));
    }

    @Test
    void nullFeeAmountMismatchesWholeOrderNotPartialSum() {
        List<String> exceptions = new ArrayList<>();
        // OBS-1 一行金额 null、一行 10.00：不得只按 10.00 求和与本地相等误判 matched
        var fees = List.of(fee("OBS-1", null, "USD"), fee("OBS-1", "10.00", "USD"),
                fee("OBS-2", "8.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("10.00"), "USD"),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"));
        var result = assertDoesNotThrow(() ->
                new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                        .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add));
        assertEquals(2, result.ordersCompared());
        assertEquals(1, result.matched());
        assertEquals(1, result.mismatched(), "含金额缺失行的单判 mismatched");
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("OBS-1") && exceptions.get(0).contains("金额缺失"));
    }

    @Test
    void blankOrderNoAndNullRowMismatchAndBatchContinues() {
        List<String> exceptions = new ArrayList<>();
        var fees = Arrays.asList(fee("  ", "10.00", "USD"), null, fee("OBS-2", "8.00", "USD"));
        Map<String, LocalFee> local = Map.of("OBS-2",
                new LocalFee(new BigDecimal("8.00"), "USD"));
        var result = assertDoesNotThrow(() ->
                new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                        .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add));
        assertEquals(3, result.ordersCompared(), "无单号行/空行各计一单对照");
        assertEquals(1, result.matched());
        assertEquals(2, result.mismatched());
        assertEquals(2, exceptions.size(), "无单号行与空行各落一条异常");
    }

    @Test
    void nullFeeListLandsExceptionNotCrash() {
        List<String> exceptions = new ArrayList<>();
        var result = assertDoesNotThrow(() ->
                new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                        .reconcile(null, no -> Optional.empty(), exceptions::add));
        assertEquals(0, result.ordersCompared());
        assertEquals(0, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(1, exceptions.size(), "费用列表缺失明示落异常，不静默当无单");
    }

    @Test
    void nullOptionalFromLookupTreatedAsNoLocalFee() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", "USD"), fee("OBS-2", "8.00", "USD"));
        var result = assertDoesNotThrow(() ->
                new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                        .reconcile(fees,
                                no -> "OBS-1".equals(no) ? null
                                        : Optional.of(new LocalFee(new BigDecimal("8.00"), "USD")),
                                exceptions::add));
        assertEquals(1, result.matched());
        assertEquals(1, result.mismatched(), "查口返回 null 按无对应计费判 mismatched");
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("无对应计费"));
    }

    @Test
    void nullLookupAndNullSinkDoNotCrashBatch() {
        var fees = List.of(fee("OBS-1", "10.00", "USD"));
        var noLookup = assertDoesNotThrow(() ->
                new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                        .reconcile(fees, null, new ArrayList<String>()::add));
        assertEquals(1, noLookup.mismatched(), "查口缺失判 mismatched 不崩");
        assertEquals(0, noLookup.matched());

        Map<String, LocalFee> local = Map.of("OBS-1", new LocalFee(null, "USD"));
        var noSink = assertDoesNotThrow(() ->
                new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                        .reconcile(fees, no -> Optional.ofNullable(local.get(no)), null));
        assertEquals(1, noSink.mismatched(), "落点缺失仍判 mismatched 不崩");
        assertEquals(0, noSink.matched());
    }

    @Test
    void sinkThrowingDoesNotInterruptBatchAndIsCounted() {
        var fees = List.of(fee("OBS-1", "10.00", "USD"), fee("OBS-2", "8.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(null, "USD"),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"));
        var result = assertDoesNotThrow(() ->
                new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                        .reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                                msg -> { throw new IllegalStateException("sink down"); }));
        assertEquals(1, result.matched(), "落点抛错不中断整批");
        assertEquals(1, result.mismatched());
        assertEquals(1, result.sinkFailures(), "落点失败计数登记，调用方据此告警补落");
    }

    @Test
    void lookupThrowingMismatchesThatOrderAndBatchContinues() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", "USD"), fee("OBS-2", "8.00", "USD"));
        var result = assertDoesNotThrow(() ->
                new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                        .reconcile(fees, no -> {
                            if ("OBS-1".equals(no)) {
                                throw new IllegalStateException("local fee store down");
                            }
                            return Optional.of(new LocalFee(new BigDecimal("8.00"), "USD"));
                        }, exceptions::add));
        assertEquals(1, result.matched(), "查口抛错不中断整批");
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("OBS-1"));
    }
}
