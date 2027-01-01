// 文件说明：QA 第166轮独立黑盒，核验深挖七十六轮 D-165-01 修复
// （身份字段/币种 NFKC 兼容归一、自由文本保留原样，对照层/拉取层
// 两侧同口径），只经公开 API。来源：QA165 报告 D-165-01。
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

/** QA166：D-165-01 关闭实证（用 Deep76 未用字符集交叉验证）。 */
class LingxingConnectorQa166Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void compatibilityVariantsAggregateMatched() {
        // 带圈数字①→1、上标²→2、罗马Ⅷ→VIII、全角连字符－→-、连字ﬀ→ff
        String[] variants = {"OBS-①", "OBS-2²", "OBS-Ⅷ", "ＯＢＳ－9", "OBS-ﬀ"};
        String[] normalized = {"OBS-1", "OBS-22", "OBS-VIII", "OBS-9", "OBS-ff"};
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String v : variants) {
            fees.add(fee(v, "2.00", "ＵＳＤ"));
        }
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("2.00"), "USD"),
                "OBS-22", new LocalFee(new BigDecimal("2.00"), "USD"),
                "OBS-VIII", new LocalFee(new BigDecimal("2.00"), "USD"),
                "OBS-9", new LocalFee(new BigDecimal("2.00"), "USD"),
                "OBS-ff", new LocalFee(new BigDecimal("2.00"), "USD"));
        List<String> queried = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(5, result.ordersCompared());
        assertEquals(5, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of(normalized), queried, "查口只收到 NFKC 归一单号");
    }

    @Test
    void fullwidthAmountDiffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("ＯＢＳ－166", "10.00", "ＵＳＤ"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("9.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("OBS-166"), "异常信息用归一单号");
        assertFalse(exceptions.get(0).contains("Ｏ"), "异常信息不带全角字符");
    }

    @Test
    void localSideFullwidthCurrencyAlsoNormalized() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-167", "10.00", "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), "ＵＳＤ")),
                        exceptions::add);
        assertEquals(1, result.matched(), "本地侧全角币种同口径归一");
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pullLayerIdentityNfkcFreeTextVerbatim() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"ＯＢＳ－①","customerCode":"ＣＵＳＴ",
                 "currency":"ＵＳＤ",
                 "receiver":{"name":"Ｊｏｈｎ","address":"１２３ Ｍａｉｎ"},
                 "items":[{"sku":"ＳＫＵ－²","qty":1,
                           "productName":"ＡＢＣ ｶﾞ"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-1", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-1", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode());
        assertEquals("USD", cmd.declaredCurrency());
        assertEquals("SKU-2", cmd.lines().get(0).externalSku());
        assertEquals("Ｊｏｈｎ", cmd.recipientName(), "自由文本全角保留原样");
        assertEquals("ＡＢＣ ｶﾞ", cmd.lines().get(0).declaredName());
    }
}
