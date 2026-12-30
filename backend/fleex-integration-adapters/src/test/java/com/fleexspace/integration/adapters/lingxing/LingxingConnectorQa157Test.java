package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.adapters.lingxing.LingxingFeeReconciliationService.LocalFee;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** QA157 黑盒：D-156-01 币种缺失修复核验（只经公开 API）。 */
class LingxingConnectorQa157Test {

    private LingxingOmsClient.LingxingFee fee(String no, String amount, String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void multipleMissingCurrencyRowsOneExceptionPerOrder() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", null), fee("OBS-1", "2.50", ""),
                fee("OBS-1", "1.00", "USD"), fee("OBS-2", "8.00", null));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("13.50"), "USD"),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(2, r.ordersCompared());
        assertEquals(0, r.matched(), "含币种缺失行不得 matched");
        assertEquals(2, r.mismatched());
        assertEquals(2, ex.size(), "每单币种缺失只落一条异常，不按行刷屏");
        assertTrue(ex.stream().allMatch(m -> m.contains("币种缺失")));
    }

    @Test
    void missingCurrencyWithLocalMissingStillOneException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS-9", "10.00", null)),
                        no -> Optional.empty(), ex::add);
        assertEquals(0, r.matched());
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "币种缺失异常已落，不叠加本地无计费异常");
        assertTrue(ex.get(0).contains("币种缺失"));
    }

    @Test
    void paddedCurrencyNormalizedAndMatches() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", " USD "), fee("OBS-1", "2.50", "USD"));
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("12.50"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(1, r.matched(), "带空格币种归一后照常对照");
        assertEquals(0, r.mismatched());
        assertTrue(ex.isEmpty());
    }

    @Test
    void feePageRejectionIndexesAndPaddedCurrencyKept() {
        LingxingTransport transport = (url, headers, body) -> """
                {"code":0,"data":{"records":[
                  {"outboundOrderNo":"OBS-1","feeType":"FREIGHT","amount":10.00,"currency":" USD "},
                  {"outboundOrderNo":"OBS-2","feeType":"FREIGHT","amount":8.00},
                  {"outboundOrderNo":"OBS-3","feeType":"FREIGHT","amount":5.00,"currency":"EUR"}
                ]}}""";
        List<LingxingOmsClient.RejectedOrder> sink = new ArrayList<>();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L, sink::add);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(2, page.fees().size());
        assertEquals("USD", page.fees().get(0).currency(), "入对照币种已去空格");
        assertEquals(1, page.rejections().size());
        assertEquals(1, page.rejections().get(0).index(), "拒绝行索引指向原报文行");
        assertTrue(page.rejections().get(0).reason().contains("币种缺失"));
        assertEquals(page.rejections(), sink, "拒绝逐条经 sink 落点");
    }
}
