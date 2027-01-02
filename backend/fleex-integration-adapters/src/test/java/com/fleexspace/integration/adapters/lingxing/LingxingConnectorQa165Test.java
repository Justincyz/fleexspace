// 文件说明：QA 第165轮独立黑盒，核验深挖七十五轮 D-164-01 修复
// （Cn 未分配/Co 私用/U+FFFD 替换符/Me·Mc 组合记号归一，对照层/
// 拉取层两侧同口径，Me/Mc 身份内部去除、自由文本保留），只经公开 API。
// 来源：QA164 报告 D-164-01。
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

/** QA165：D-164-01 关闭实证。 */
class LingxingConnectorQa165Test {

    /** QA164 探针 7 类 + 增补私用 U+F0000/U+10FFFD 邻域私用。 */
    private static final String[] PADDING = {
            "\u0378", "\u2065", // Cn
            "\uE000", "\uF8FF", // Co
            "\uDB80\uDC00", // U+F0000 增补私用
            "\uFFFD", "\uA670", "\u093E"}; // 替换符/Me/Mc（边缘填充去除；内部组合记号 D-179-01 通则归一 '-'）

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
            fees.add(fee(pad + "OBS-165" + pad, "1.00", pad + "USD" + pad));
        }
        Map<String, LocalFee> local = Map.of("OBS-165",
                new LocalFee(new BigDecimal(PADDING.length + ".00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared());
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("OBS-165"), queried, "查口只收到归一单号一次");
    }

    @Test
    void paddedAmountDiffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("\uE000OBS-166\uFFFD", "10.00", "\uA670USD"));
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
            var fees = List.of(fee("OBS-167", "10.00",
                    lingxingSide ? "\u0378\uE000\uFFFD" : "USD"));
            var result = new LingxingFeeReconciliationService(
                    new BigDecimal("0.01")).reconcile(fees, no -> Optional.of(
                    new LocalFee(new BigDecimal("10.00"),
                            lingxingSide ? "USD" : "\uA670\u093E")),
                    exceptions::add);
            assertEquals(1, result.mismatched(), "纯填充币种视同缺失");
            assertEquals(1, exceptions.size());
        }
    }

    @Test
    void identityInternalRemovedFreeTextKept() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"OBS\\uE000-168","customerCode":"CU\\uFFFDST",
                 "currency":"U\\u093ESD",
                 "receiver":{"name":"\\u0915\\u093E\\u092E"},
                 "items":[{"sku":"SK\\uDB80\\uDC00U","qty":1,
                           "productName":"A\\u20DDB \\uE000x"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-168", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-168", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode());
        assertEquals("U-SD", cmd.declaredCurrency(),
                "身份字段内部 Mc 记号归一 '-'（D-179-01 通则）");
        assertEquals("SKU", cmd.lines().get(0).externalSku());
        assertEquals("\u0915\u093E\u092E", cmd.recipientName(),
                "自由文本 Mc 合法语义保留");
        assertEquals("A\u20DDB \uE000x", cmd.lines().get(0).declaredName());
        var pure = new ObjectMapper().readTree(
                "{\"outboundOrderNo\":\"\\uE000\\uFFFD\\uA670\",\"items\":[]}");
        assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> LingxingOmsClient.mapOrder(pure), "纯填充单号明示拒绝");
    }
}
