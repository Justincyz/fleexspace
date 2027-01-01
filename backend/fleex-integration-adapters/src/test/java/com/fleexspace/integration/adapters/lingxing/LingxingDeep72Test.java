// 文件说明：深挖七十二轮回归测试，验证 QA161 缺陷 D-161-01 修复——
// 零宽字符族填充在对照层与拉取层两侧同口径归一，不拆单误报。
// 来源：qa/reports/QA核验报告-第161轮-深挖七十一轮黑盒.md D-161-01。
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
 * 深挖七十二轮：QA161 缺陷 D-161-01 修复。
 * 零宽字符族（U+200B 零宽空格、U+200C 零宽非连接符、
 * U+200D 零宽连接符、U+2060 词连接符，网页/聊天复制粘贴常见）
 * 须与 Unicode 空白同口径归一：对照层单号/币种两侧、
 * 拉取层 text() 一致，同单不得拆单误报；纯零宽字符视同缺失。
 */
class LingxingDeep72Test {

    private static final String ZWSP = "\u200B"; // 零宽空格
    private static final String ZWNJ = "\u200C"; // 零宽非连接符
    private static final String ZWJ = "\u200D";  // 零宽连接符
    private static final String WJ = "\u2060";   // 词连接符

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void zeroWidthPaddedAndCleanOrderNoAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee(ZWSP + "OBS-1" + ZWSP, "10.00", "USD"),
                fee(WJ + "OBS-1" + ZWNJ, "2.50", "USD"),
                fee(ZWJ + "OBS-1" + WJ, "1.00", "USD"));
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("13.50"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(1, result.ordersCompared(), "零宽字符归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void zeroWidthPaddedCurrencyNormalizesBothSides() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-2", "10.00", ZWSP + "usd" + WJ));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), ZWNJ + "USD" + ZWJ)),
                        exceptions::add);
        assertEquals(1, result.matched(), "币种两侧零宽字符归一后同币种");
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void zeroWidthOnlyOrderNoAndCurrencyTreatedAsMissing() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee(ZWSP + WJ, "10.00", "USD"),
                fee("OBS-3", "10.00", ZWNJ + ZWJ));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), "USD")), exceptions::add);
        assertEquals(0, result.matched(), "纯零宽字符单号/币种视同缺失不判 matched");
        assertEquals(2, result.mismatched());
        assertEquals(2, exceptions.size(), "单号缺失与币种缺失各落一条异常");
    }

    @Test
    void feePageAndMapOrderStripZeroWidthChars() throws Exception {
        LingxingTransport transport = (url, headers, body) -> "{\"code\":0,\"data\":{\"records\":["
                + "{\"outboundOrderNo\":\"" + ZWSP + "OBS-1" + WJ + "\","
                + "\"referenceNo\":\"" + ZWNJ + "REF-1" + ZWJ + "\","
                + "\"feeType\":\"" + ZWSP + "FREIGHT" + ZWSP + "\",\"amount\":10.00,"
                + "\"currency\":\"" + WJ + "usd" + ZWSP + "\"},"
                + "{\"outboundOrderNo\":\"" + ZWSP + WJ + "\",\"amount\":1.00,"
                + "\"currency\":\"USD\"}"
                + "]}}";
        List<LingxingOmsClient.RejectedOrder> rejected = new ArrayList<>();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L, rejected::add);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(1, page.fees().size(), "纯零宽字符单号行明示拒绝");
        assertEquals(1, page.rejections().size());
        assertEquals("OBS-1", page.fees().get(0).outboundOrderNo());
        assertEquals("REF-1", page.fees().get(0).referenceNo());
        assertEquals("FREIGHT", page.fees().get(0).feeType());
        assertEquals("USD", page.fees().get(0).currency());

        var mapper = new ObjectMapper();
        var cmd = LingxingOmsClient.mapOrder(mapper.readTree(
                "{\"outboundOrderNo\":\"" + ZWSP + "OBS-1" + WJ + "\"}"));
        assertEquals("LINGXING:OBS-1", cmd.businessIdentityKey(),
                "身份键零宽字符归一");
        var fallback = LingxingOmsClient.mapOrder(mapper.readTree(
                "{\"outboundOrderNo\":\"" + ZWNJ + ZWJ + "\","
                        + "\"referenceNo\":\"" + WJ + "REF-2" + ZWSP + "\"}"));
        assertEquals("LINGXING:REF-2", fallback.businessIdentityKey(),
                "出库单号纯零宽字符回落参考单号");
    }
}
