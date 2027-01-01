// 文件说明：QA 第167轮独立黑盒，核验深挖七十七轮 D-166-01 修复
// （身份字段/币种西里尔希腊同形字+十进制数字映射归一、自由文本
// 保留原样，对照层/拉取层两侧同口径），只经公开 API。
// 来源：QA166 报告 D-166-01。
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

/** QA167：D-166-01 关闭实证（用 Deep77 未用字符集交叉验证）。 */
class LingxingConnectorQa167Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void unusedHomoglyphAndDigitScriptsAggregateMatched() {
        // Deep77 未用：西里尔小写大写形 в/н/к/м/т、希腊 τ/κ、
        // 天城文数字 १(U+0967)、孟加拉数字 ১(U+09E7)、泰文数字 ๑(U+0E51)
        String[] variants = {
                "овѕ-1",   // 小写西里尔 о/в/ѕ -> obs-1
                "OBS-१",   // 天城文一
                "OBS-১",   // 孟加拉一
                "OBS-๑",   // 泰文一
                "τKU-2",   // 希腊 τ U+03C4 -> t
                "κu-3"};   // 希腊 κ U+03BA -> k
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String v : variants) {
            fees.add(fee(v, "2.00", "USD"));
        }
        Map<String, LocalFee> local = Map.of(
                "obs-1", new LocalFee(new BigDecimal("2.00"), "USD"),
                "OBS-1", new LocalFee(new BigDecimal("6.00"), "USD"),
                "tKU-2", new LocalFee(new BigDecimal("2.00"), "USD"),
                "ku-3", new LocalFee(new BigDecimal("2.00"), "USD"));
        List<String> queried = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(4, result.ordersCompared(), "同形字/异体数字归一后聚合四单");
        assertEquals(4, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("obs-1", "OBS-1", "tKU-2", "ku-3"), queried,
                "查口只收到归一单号");
    }

    @Test
    void homoglyphAmountDiffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        // 希腊 Ο + 天城文数字，金额差异只落一条且信息用归一单号
        var fees = List.of(fee("ΟBS-१६७", "10.00", "UЅD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("9.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("OBS-167"), "异常信息用归一单号");
        assertFalse(exceptions.get(0).contains("Ο"), "异常信息不带希腊同形字");
        assertFalse(exceptions.get(0).contains("१"), "异常信息不带天城文数字");
    }

    @Test
    void localSideHomoglyphCurrencyAlsoNormalized() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-168", "10.00", "USD"),
                fee("OBS-169", "10.00", "EUR"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(no.endsWith("169")
                        ? new LocalFee(new BigDecimal("10.00"), "ΕUR")
                        : new LocalFee(new BigDecimal("10.00"), "UЅD")),
                        exceptions::add);
        assertEquals(2, result.matched(), "本地侧同形字币种同口径归一");
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pullLayerUnusedScriptsIdentityFreeTextVerbatim() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"τКU-१",
                 "customerCode":"κuѕт",
                 "currency":"ΕUR",
                 "receiver":{"name":"Јоhn १","address":"१२३ Main"},
                 "items":[{"sku":"ЅКU-১","qty":1,
                           "productName":"τКU gadget ๑"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("tKU-1", cmd.externalOrderNo());
        assertEquals("LINGXING:tKU-1", cmd.businessIdentityKey());
        assertEquals("kust", cmd.storeCode());
        assertEquals("EUR", cmd.declaredCurrency());
        assertEquals("SKU-1", cmd.lines().get(0).externalSku());
        assertEquals("Јоhn १", cmd.recipientName(), "自由文本保留原样");
        assertEquals("१२३ Main", cmd.recipientAddress(), "自由文本地址保留原样");
        assertEquals("τКU gadget ๑", cmd.lines().get(0).declaredName());
    }
}
