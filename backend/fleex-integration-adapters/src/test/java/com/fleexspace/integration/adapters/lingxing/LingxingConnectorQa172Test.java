// 文件说明：QA 第172轮独立黑盒，核验深挖八十二轮 D-171-01 修复
// （分隔符变体族+切罗基/傈僳/加拿大原住民同形字归一、真下划线等
// 真分隔符保留、自由文本保留原样，对照层/拉取层两侧同口径），
// 只经公开 API。来源：QA171 报告 D-171-01。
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

/** QA172：D-171-01 关闭实证（用 Deep82 未用组合交叉验证）。 */
class LingxingConnectorQa172Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void separatorVariantsMixedWithHomoglyphsAggregateMatched() {
        // Deep82 未用组合：同形字 Ᏼ=B Ꭵ=i ꓭ=C 与分隔符变体混写，
        // 六写法同单 B i C - 172
        String[] variants = {
                "ᏴᎥꓭ﹍172", "BᎥC∶172", "Ᏼiꓭ；172",
                "Biꓭ｜172", "ᏴᎥC～172", "BᎥꓭ¦172"};
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String v : variants) {
            fees.add(fee(v, "1.00", "USD"));
        }
        List<String> queried = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.of(new LocalFee(new BigDecimal("6.00"), "USD"));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(), "分隔符变体+同形字混写聚合一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("BiC-172"), queried, "查口只收到归一单号一次");
    }

    @Test
    void variantDiffSingleCleanExceptionAndGenuineUnderscoreDistinct() {
        List<String> exceptions = new ArrayList<>();
        // 变体形金额差异：单条干净异常；真下划线单号是另一单，不混同
        var fees = List.of(fee("OᏴS﹏172", "10.00", "USD"),
                fee("OBS_172", "5.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-172", new LocalFee(new BigDecimal("9.00"), "USD"),
                "OBS_172", new LocalFee(new BigDecimal("5.00"), "USD"));
        List<String> queried = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(2, result.ordersCompared(), "变体形与真下划线为两单");
        assertEquals(1, result.matched(), "真下划线单 matched");
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("OBS-172"), "异常信息用归一单号");
        assertFalse(exceptions.get(0).contains("﹏"));
        assertFalse(exceptions.get(0).contains("Ᏼ"));
        assertTrue(queried.contains("OBS_172"), "真下划线保留原样查口");
    }

    @Test
    void localSideHomoglyphCurrencyAlsoNormalized() {
        List<String> exceptions = new ArrayList<>();
        // 本地侧币种同形字：ꓭ=C 冒充、Ꮪ=S（既有口径交叉）
        var fees = List.of(fee("OBS-173", "10.00", "USD"),
                fee("OBS-174", "10.00", "CAD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-173", new LocalFee(new BigDecimal("10.00"), "UᏚD"),
                "OBS-174", new LocalFee(new BigDecimal("10.00"), "ꓭAD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                        exceptions::add);
        assertEquals(2, result.matched(), "本地侧同形字币种同口径归一");
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pullLayerVariantsIdentityFreeTextVerbatim() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"ᏴᎥꓭ꞉9",
                 "customerCode":"ꓭust﹏2",
                 "currency":"UᏚD",
                 "receiver":{"name":"Ᏼhn DᎥe","address":"9﹍Main St"},
                 "items":[{"sku":"ꓭKU∼3","qty":1,
                           "productName":"Ᏼadget ｜"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("BiC-9", cmd.externalOrderNo(),
                "拉取层单号同形字+冒号变体归一");
        assertEquals("LINGXING:BiC-9", cmd.businessIdentityKey());
        assertEquals("Cust-2", cmd.storeCode(),
                "拉取层客户码傈僳同形字+波浪低线归一");
        assertEquals("USD", cmd.declaredCurrency(),
                "拉取层币种同形字归一");
        assertEquals("CKU-3", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 同形字+波浪算子归一");
        assertEquals("Ᏼhn DᎥe", cmd.recipientName(), "自由文本姓名保留原样");
        assertEquals("9﹍Main St", cmd.recipientAddress(),
                "自由文本地址保留下划线变体原样");
        assertEquals("Ᏼadget ｜", cmd.lines().get(0).declaredName());
    }
}
