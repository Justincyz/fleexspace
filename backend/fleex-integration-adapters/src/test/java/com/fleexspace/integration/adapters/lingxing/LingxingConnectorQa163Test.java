// 文件说明：QA 第163轮独立黑盒，核验深挖七十三轮 D-162-01 Cf 格式
// 字符族归一修复（对照层/拉取层两侧同口径、身份内部去除、自由文本
// 连接符保留），只经公开 API。来源：QA162 报告 D-162-01。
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

/** QA163：D-162-01 关闭实证。 */
class LingxingConnectorQa163Test {

    private static final String[] PADDING = {
            "\u00AD", "\u034F", "\u061C", "\u180E", "\u200E", "\u200F",
            "\u202A", "\u202C", "\u2066", "\u2069", "\uFE0F"};

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void cfPaddedSameOrderAggregatesMatched() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        List<String> queried = new ArrayList<>();
        for (String pad : PADDING) {
            fees.add(fee(pad + "OBS-163" + pad, "1.00", pad + "USD" + pad));
        }
        Map<String, LocalFee> local = Map.of("OBS-163",
                new LocalFee(new BigDecimal("11.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared());
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("OBS-163"), queried, "查口只收到归一单号一次");
    }

    @Test
    void cfPaddedAmountDiffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("\u202AOBS-164\u2069", "10.00", "\u00ADUSD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("9.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        for (String pad : PADDING) {
            assertFalse(exceptions.get(0).contains(pad),
                    "异常信息不带格式字符");
        }
    }

    @Test
    void pureCfCurrencyMissingBothSides() {
        for (boolean lingxingSide : new boolean[]{true, false}) {
            List<String> exceptions = new ArrayList<>();
            var fees = List.of(fee("OBS-165", "10.00",
                    lingxingSide ? "\u200E\u2066" : "USD"));
            var result = new LingxingFeeReconciliationService(
                    new BigDecimal("0.01")).reconcile(fees, no -> Optional.of(
                    new LocalFee(new BigDecimal("10.00"),
                            lingxingSide ? "USD" : "\u00AD\uFE0F")),
                    exceptions::add);
            assertEquals(1, result.mismatched(), "纯 Cf 币种视同缺失");
            assertEquals(1, exceptions.size());
        }
    }

    @Test
    void identityInternalCfRemovedFreeTextJoinerKept() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"OBS\\u202A-166","customerCode":"CU\\u2066ST",
                 "currency":"U\\u00ADSD",
                 "receiver":{"name":"A\\u200CB"},
                 "items":[{"sku":"SK\\uFE0FU","qty":1,
                           "productName":"P\\u200DQ"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-166", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-166", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode());
        assertEquals("USD", cmd.declaredCurrency());
        assertEquals("SKU", cmd.lines().get(0).externalSku());
        assertEquals("A\u200CB", cmd.recipientName(), "自由文本内部连接符保留");
        assertEquals("P\u200DQ", cmd.lines().get(0).declaredName());
        var pure = new ObjectMapper().readTree(
                "{\"outboundOrderNo\":\"\\u202A\\u2069\",\"items\":[]}");
        assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> LingxingOmsClient.mapOrder(pure), "纯 Cf 单号明示拒绝");
    }
}
