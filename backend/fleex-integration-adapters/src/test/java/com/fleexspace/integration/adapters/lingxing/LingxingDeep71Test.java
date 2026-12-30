package com.fleexspace.integration.adapters.lingxing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.adapters.lingxing.LingxingFeeReconciliationService.LocalFee;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 深挖七十一轮：QA160 缺陷 D-160-01 修复。
 * Unicode 空白填充（全角空格 U+3000、不换行空格 U+00A0 等，
 * 中文 Excel/输入法复制常见）须与普通空格同口径归一：
 * 对照层单号/币种两侧、拉取层 text() 一致，
 * 同单不得拆单双双误报；纯 Unicode 空白视同缺失。
 */
class LingxingDeep71Test {

    private static final String FW = "\u3000";   // 全角空格 U+3000
    private static final String NBSP = "\u00A0"; // 不换行空格 U+00A0

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void unicodePaddedAndCleanOrderNoAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee(FW + "OBS-1" + FW, "10.00", "USD"),
                fee(NBSP + "OBS-1" + NBSP, "2.50", "USD"));
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("12.50"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(1, result.ordersCompared(), "Unicode 空白归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty(), "不得拆单双双误报差异异常");
    }

    @Test
    void unicodePaddedCurrencyNormalizesBothSides() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-2", "10.00", NBSP + "usd" + FW));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), FW + "USD" + NBSP)),
                        exceptions::add);
        assertEquals(1, result.matched(), "币种两侧 Unicode 空白归一后同币种");
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void unicodeBlankOnlyOrderNoAndCurrencyTreatedAsMissing() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee(FW + NBSP, "10.00", "USD"),
                fee("OBS-3", "10.00", NBSP + FW));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), "USD")), exceptions::add);
        assertEquals(0, result.matched(), "纯 Unicode 空白单号/币种视同缺失不判 matched");
        assertEquals(2, result.mismatched());
        assertEquals(2, exceptions.size(), "单号缺失与币种缺失各落一条异常");
    }

    @Test
    void feePageAndMapOrderStripUnicodeWhitespace() throws Exception {
        LingxingTransport transport = (url, headers, body) -> "{\"code\":0,\"data\":{\"records\":["
                + "{\"outboundOrderNo\":\"" + FW + "OBS-1" + NBSP + "\","
                + "\"referenceNo\":\"" + NBSP + "REF-1" + FW + "\","
                + "\"feeType\":\"" + FW + "FREIGHT" + FW + "\",\"amount\":10.00,"
                + "\"currency\":\"" + NBSP + "usd" + FW + "\"},"
                + "{\"outboundOrderNo\":\"" + FW + NBSP + "\",\"amount\":1.00,"
                + "\"currency\":\"USD\"}"
                + "]}}";
        List<LingxingOmsClient.RejectedOrder> rejected = new ArrayList<>();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L, rejected::add);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(1, page.fees().size(), "纯 Unicode 空白单号行明示拒绝");
        assertEquals(1, page.rejections().size());
        assertEquals("OBS-1", page.fees().get(0).outboundOrderNo());
        assertEquals("REF-1", page.fees().get(0).referenceNo());
        assertEquals("FREIGHT", page.fees().get(0).feeType());
        assertEquals("USD", page.fees().get(0).currency());

        var mapper = new ObjectMapper();
        var cmd = LingxingOmsClient.mapOrder(mapper.readTree(
                "{\"outboundOrderNo\":\"" + FW + "OBS-1" + NBSP + "\"}"));
        assertEquals("LINGXING:OBS-1", cmd.businessIdentityKey(),
                "身份键 Unicode 空白归一");
        var fallback = LingxingOmsClient.mapOrder(mapper.readTree(
                "{\"outboundOrderNo\":\"" + NBSP + FW + "\","
                        + "\"referenceNo\":\"" + FW + "REF-2" + NBSP + "\"}"));
        assertEquals("LINGXING:REF-2", fallback.businessIdentityKey(),
                "出库单号纯 Unicode 空白回落参考单号");
    }
}
