// 文件说明：QA 第164轮独立黑盒，核验深挖七十四轮 D-163-01 修复
// （增补平面 Cf/Mn 按 code point 判定、Cc 控制字符、空白冒充字符族
// 归一，对照层/拉取层两侧同口径，自由文本合法字符保留），
// 只经公开 API。来源：QA163 报告 D-163-01。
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

/** QA164：D-163-01 关闭实证。 */
class LingxingConnectorQa164Test {

    /** QA163 探针 9 类 + 增补 Cf（乐谱/速记）与增补 Mn（希坦/杜普洛扬）。 */
    private static final String[] PADDING = {
            "\uDB40\uDC01", "\uDB40\uDC20", "\uDB40\uDD00", // E0001/E0020/E0100
            "\u0001", "\u007F", "\u0085",
            "\u3164", "\u2800", "\uFFFC",
            "\uD834\uDD73", // U+1D173 乐谱 Cf
            "\uD82F\uDCA0", // U+1BCA0 速记 Cf
            "\uD81B\uDFE4", // U+16FE4 希坦 Mn
            "\u115F", "\u1160", "\uFFA0"}; // 空白冒充补全

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void paddedSameOrderAggregatesMatched() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        List<String> queried = new ArrayList<>();
        for (String pad : PADDING) {
            fees.add(fee(pad + "OBS-164" + pad, "1.00", pad + "USD" + pad));
        }
        Map<String, LocalFee> local = Map.of("OBS-164",
                new LocalFee(new BigDecimal(String.valueOf(PADDING.length) + ".00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared());
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("OBS-164"), queried, "查口只收到归一单号一次");
    }

    @Test
    void paddedAmountDiffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("\uDB40\uDC01OBS-165\u0001", "10.00", "\u3164USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("9.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        for (String pad : PADDING) {
            assertFalse(exceptions.get(0).contains(pad), "异常信息不带填充字符");
        }
    }

    @Test
    void purePaddingCurrencyMissingBothSides() {
        for (boolean lingxingSide : new boolean[]{true, false}) {
            List<String> exceptions = new ArrayList<>();
            var fees = List.of(fee("OBS-166", "10.00",
                    lingxingSide ? "\uDB40\uDC20\u007F\u2800" : "USD"));
            var result = new LingxingFeeReconciliationService(
                    new BigDecimal("0.01")).reconcile(fees, no -> Optional.of(
                    new LocalFee(new BigDecimal("10.00"),
                            lingxingSide ? "USD" : "\u0001\u3164")),
                    exceptions::add);
            assertEquals(1, result.mismatched(), "纯填充币种视同缺失");
            assertEquals(1, exceptions.size());
        }
    }

    @Test
    void identityInternalRemovedFreeTextKept() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"OBS\\uDB40\\uDC01-167","customerCode":"CU\\u0001ST",
                 "currency":"U\\u3164SD",
                 "receiver":{"name":"A\\uD83D\\uDE00B"},
                 "items":[{"sku":"SK\\uDB40\\uDD00U","qty":1,
                           "productName":"Cafe\\u0301 \\uFFFCx"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-167", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-167", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode());
        assertEquals("USD", cmd.declaredCurrency());
        assertEquals("SKU", cmd.lines().get(0).externalSku());
        assertEquals("A\uD83D\uDE00B", cmd.recipientName(), "自由文本增补平面合法字符保留");
        assertEquals("Cafe\u0301 \uFFFCx", cmd.lines().get(0).declaredName());
        var pure = new ObjectMapper().readTree(
                "{\"outboundOrderNo\":\"\\uDB40\\uDC01\\u0001\\u3164\",\"items\":[]}");
        assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> LingxingOmsClient.mapOrder(pure), "纯填充单号明示拒绝");
    }
}
