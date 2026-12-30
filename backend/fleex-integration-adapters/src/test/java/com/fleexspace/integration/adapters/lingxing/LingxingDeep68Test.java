package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.adapters.lingxing.LingxingFeeReconciliationService.LocalFee;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 深挖六十八轮：QA157 缺陷 D-157-01 修复。
 * 本地计费币种缺失（null/空白）不得被静默当同币种判 matched：
 * 直接判 mismatched 落异常。币种两侧统一 trim+大写归一后比较。
 */
class LingxingDeep68Test {

    @Test
    void nullLocalCurrencyDoesNotSilentlyMatch() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                new BigDecimal("10.00"), "USD"));
        // 金额恰相等，旧口径本地币种 null 被静默当同币种误判 matched 零异常
        Map<String, LocalFee> local = Map.of("OBS-1", new LocalFee(new BigDecimal("10.00"), null));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(1, result.ordersCompared());
        assertEquals(0, result.matched(), "本地币种缺失不得静默判 matched");
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "本地币种缺失只落一条异常");
        assertTrue(exceptions.get(0).contains("本系统") && exceptions.get(0).contains("币种缺失"));
    }

    @Test
    void blankLocalCurrencyMismatchesAndDoesNotPoisonOthers() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                        new BigDecimal("10.00"), "USD"),
                new LingxingOmsClient.LingxingFee("OBS-2", null, "FREIGHT",
                        new BigDecimal("8.00"), "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("10.00"), "  "),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(2, result.ordersCompared());
        assertEquals(1, result.matched(), "币种齐全单照常 matched");
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("币种缺失"));
    }

    @Test
    void currencyCaseAndWhitespaceNormalizedOnBothSides() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                        new BigDecimal("10.00"), " usd "),
                new LingxingOmsClient.LingxingFee("OBS-1", null, "HANDLING",
                        new BigDecimal("2.50"), "Usd"));
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("12.50"), " USD "));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(1, result.matched(), "大小写/空白差异归一后同币种应 matched");
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty(), "归一后同币种不落异常");
    }

    @Test
    void normalizedDifferentCurrenciesStillMismatch() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                new BigDecimal("10.00"), "usd"));
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("10.00"), " eur "));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(0, result.matched());
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("USD") && exceptions.get(0).contains("EUR"),
                "异常信息币种应为归一后大写");
    }
}
