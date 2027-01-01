// 文件说明：QA 第170轮独立黑盒，核验深挖八十轮 D-169-01 修复
// （切罗基/傈僳/加拿大原住民同形字、圆点分隔符族归一、自由文本
// 保留原样，对照层/拉取层两侧同口径），只经公开 API。
// 来源：QA169 报告 D-169-01。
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

/** QA170：D-169-01 关闭实证（用 Deep80 未用组合交叉验证）。 */
class LingxingConnectorQa170Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void newHomoglyphsAndDotSeparatorsAggregateMatched() {
        // Ꮟ=b Ꮎ=O Ꮪ=S Ꮯ=C ꓠ=N ᐯ=V + 圆点/斜杠分隔符七写法同单
        String[] variants = {
                "ᎾᏏᏚ•1", "OᏏS∙1", "ᎾbᏚ⋅1", "ObS՝1",
                "ᎾᏏS⸱1", "OᏏᏚ╲1", "ᎾbS∖1"};
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String v : variants) {
            fees.add(fee(v, "1.00", "USD"));
        }
        List<String> queried = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.of(new LocalFee(new BigDecimal("7.00"), "USD"));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(), "同形字+圆点分隔符归一后聚合一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("ObS-1"), queried, "查口只收到归一单号一次");
    }

    @Test
    void lisuCanadianDiffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        // 傈僳 ꓠ=N + 加拿大 ᐯ=V + 切罗基 Ꮯ=C + bullet，金额差异
        var fees = List.of(fee("ꓠᐯᏟ•170", "10.00", "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("9.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("NVC-170"), "异常信息用归一单号");
        assertFalse(exceptions.get(0).contains("ꓠ"));
        assertFalse(exceptions.get(0).contains("ᐯ"));
        assertFalse(exceptions.get(0).contains("•"));
    }

    @Test
    void localSideNewHomoglyphCurrencyAlsoNormalized() {
        List<String> exceptions = new ArrayList<>();
        // 本地侧币种切罗基 Ꮪ=S、Ꮯ=C 冒充
        var fees = List.of(fee("OBS-171", "10.00", "USD"),
                fee("OBS-172", "10.00", "CAD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-171", new LocalFee(new BigDecimal("10.00"), "UᏚD"),
                "OBS-172", new LocalFee(new BigDecimal("10.00"), "ᏟAD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                        exceptions::add);
        assertEquals(2, result.matched(), "本地侧同形字币种同口径归一");
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pullLayerNewMembersIdentityFreeTextVerbatim() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"ꓠᐯᏟ╲8",
                 "customerCode":"Ꮯust∙2",
                 "currency":"UᏚD",
                 "receiver":{"name":"ꓠnn ᐯ","address":"8•Main St"},
                 "items":[{"sku":"ᏟKU∖3","qty":1,
                           "productName":"ᎾBS gadget ⋅"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("NVC-8", cmd.externalOrderNo(),
                "拉取层单号傈僳/加拿大/切罗基+斜杠归一");
        assertEquals("LINGXING:NVC-8", cmd.businessIdentityKey());
        assertEquals("Cust-2", cmd.storeCode(),
                "拉取层客户码切罗基+圆点归一");
        assertEquals("USD", cmd.declaredCurrency(),
                "拉取层币种切罗基归一");
        assertEquals("CKU-3", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 切罗基+set minus 归一");
        assertEquals("ꓠnn ᐯ", cmd.recipientName(), "自由文本姓名保留原样");
        assertEquals("8•Main St", cmd.recipientAddress(),
                "自由文本地址保留 bullet 原样");
        assertEquals("ᎾBS gadget ⋅", cmd.lines().get(0).declaredName());
    }

    @Test
    void genuineNonLatinIdentityNotMerged() {
        // 无同形字傈僳 ꓡ 单号与归一后 N 单号仍两单
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("ꓡKU-4", "5.00", "USD"),
                fee("ꓠKU-4", "5.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "ꓡKU-4", new LocalFee(new BigDecimal("5.00"), "USD"),
                "NKU-4", new LocalFee(new BigDecimal("5.00"), "USD"));
        List<String> queried = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(2, result.ordersCompared());
        assertEquals(2, result.matched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("ꓡKU-4", "NKU-4"), queried);
    }
}
