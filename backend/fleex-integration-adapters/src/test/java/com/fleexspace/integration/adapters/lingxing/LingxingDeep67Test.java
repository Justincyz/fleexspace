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
 * 深挖六十七轮：QA156 缺陷 D-156-01 修复。
 * 费用行币种缺失（null/空白）不得被静默当同币种求和判 matched：
 * 拉取层明示拒绝落异常，对照层直接判 mismatched 落异常。
 */
class LingxingDeep67Test {

    @Test
    void nullCurrencyRowDoesNotSilentlyMatch() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                        new BigDecimal("10.00"), null),
                new LingxingOmsClient.LingxingFee("OBS-1", null, "HANDLING",
                        new BigDecimal("2.50"), "USD"));
        // 本地 USD 12.50 恰等于含无币种行的求和，旧口径误判 matched 零异常
        Map<String, LocalFee> local = Map.of("OBS-1", new LocalFee(new BigDecimal("12.50"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(1, result.ordersCompared());
        assertEquals(0, result.matched(), "币种缺失不得静默求和判 matched");
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "币种缺失只落一条异常");
        assertTrue(exceptions.get(0).contains("币种缺失"));
    }

    @Test
    void blankCurrencyOnlyOrderMismatchesAndDoesNotPoisonOthers() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(
                new LingxingOmsClient.LingxingFee("OBS-1", null, "FREIGHT",
                        new BigDecimal("10.00"), "  "),
                new LingxingOmsClient.LingxingFee("OBS-2", null, "FREIGHT",
                        new BigDecimal("8.00"), "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("10.00"), "USD"),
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
    void feePageRejectsRowsWithMissingOrBlankCurrency() {
        LingxingTransport transport = (url, headers, body) -> """
                {"code":0,"data":{"records":[
                  {"outboundOrderNo":"OBS-1","feeType":"FREIGHT","amount":10.00},
                  {"outboundOrderNo":"OBS-1","feeType":"HANDLING","amount":2.50,"currency":" "},
                  {"outboundOrderNo":"OBS-2","feeType":"FREIGHT","amount":8.00,"currency":"USD"}
                ]}}""";
        List<LingxingOmsClient.RejectedOrder> sink = new ArrayList<>();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L, sink::add);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(1, page.fees().size(), "只有币种齐全行可入对照");
        assertEquals("OBS-2", page.fees().get(0).outboundOrderNo());
        assertEquals(2, page.rejections().size(), "币种缺失/空白行须明示拒绝");
        assertEquals(2, sink.size(), "拒绝逐条落异常队列");
        assertTrue(page.rejections().stream().allMatch(r -> r.reason().contains("币种缺失")));
    }
}
