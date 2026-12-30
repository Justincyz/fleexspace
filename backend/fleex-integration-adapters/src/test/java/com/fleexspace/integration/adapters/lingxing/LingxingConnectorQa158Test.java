package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.adapters.lingxing.LingxingFeeReconciliationService.LocalFee;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** QA158 黑盒：D-157-01 本地币种缺失/归一修复核验（只经公开 API）。 */
class LingxingConnectorQa158Test {

    private LingxingOmsClient.LingxingFee fee(String no, String amount, String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    private LingxingFeeReconciliationService.ReconcileResult run(
            List<LingxingOmsClient.LingxingFee> fees, Map<String, LocalFee> local, List<String> ex) {
        return new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
    }

    @Test
    void localMissingCurrencyNeverMatched() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", "USD"), fee("OBS-2", "8.00", "USD"),
                fee("OBS-3", "5.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("10.00"), null),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), ""),
                "OBS-3", new LocalFee(new BigDecimal("5.00"), "   "));
        var r = run(fees, local, ex);
        assertEquals(3, r.ordersCompared());
        assertEquals(0, r.matched(), "本地币种缺失/空白金额相等也不得 matched（D-157-01）");
        assertEquals(3, r.mismatched());
        assertEquals(3, ex.size(), "每单只落一条本地币种缺失异常");
        assertTrue(ex.stream().allMatch(m -> m.contains("本系统计费币种缺失")));
    }

    @Test
    void caseAndPaddingNormalizedBothSides() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", "usd"), fee("OBS-1", "2.50", " Usd "),
                fee("OBS-2", "8.00", "eur"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("12.50"), " USD "),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "EUR"));
        var r = run(fees, local, ex);
        assertEquals(2, r.matched(), "两侧 trim+大写归一后照常对照");
        assertEquals(0, r.mismatched());
        assertTrue(ex.isEmpty());
    }

    @Test
    void normalizedStillDistinguishesRealMismatch() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("OBS-1", "10.00", "usd"), fee("OBS-2", "8.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("10.00"), "eur"),
                "OBS-2", new LocalFee(new BigDecimal("9.00"), "usd"));
        var r = run(fees, local, ex);
        assertEquals(0, r.matched(), "归一不得掩盖真币种不一致/金额差异");
        assertEquals(2, r.mismatched());
        assertEquals(2, ex.size());
    }

    @Test
    void feePageLowercaseCurrencyNormalized() {
        LingxingTransport transport = (url, headers, body) -> """
                {"code":0,"data":{"records":[
                  {"outboundOrderNo":"OBS-1","feeType":"FREIGHT","amount":10.00,"currency":" usd "}
                ]}}""";
        List<LingxingOmsClient.RejectedOrder> sink = new ArrayList<>();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L, sink::add);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(1, page.fees().size());
        assertEquals("USD", page.fees().get(0).currency(), "拉取层币种 trim+大写归一");
        assertTrue(page.rejections().isEmpty());
    }
}
