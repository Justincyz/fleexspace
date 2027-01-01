// 文件说明：QA 第168轮独立黑盒，核验深挖七十八轮 D-167-01 修复
// （亚美尼亚/科普特同形字、连字符族、希腊月形 Sigma Ϲ/ϲ NFKC 前
// 映射、真 Σ/ς 保留、自由文本保留原样，对照层/拉取层两侧同口径），
// 只经公开 API。来源：QA167 报告 D-167-01。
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

/** QA168：D-167-01 关闭实证（用 Deep78 未用组合交叉验证）。 */
class LingxingConnectorQa168Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void unusedHyphenFamilyMembersAggregateMatched() {
        // Deep78 聚合腿未用：figure dash U+2012、horizontal bar
        // U+2015、hyphen bullet U+2043、亚美尼亚连字符 U+058A、
        // 不换行连字符 U+2011、小 em dash U+FE58（后两者经 NFKC）
        String[] variants = {
                "OBS‒1", "OBS―1", "OBS⁃1",
                "OBS֊1", "OBS‑1", "OBS﹘1"};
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
        assertEquals(1, result.ordersCompared(), "连字符族其余成员归一后聚合一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("OBS-1"), queried, "查口只收到归一单号一次");
    }

    @Test
    void smallHomoglyphAndLunateSigmaDiffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        // 小写亚美尼亚 օ + 月形 Sigma ϲ + en dash，金额差异
        // 只落一条异常且信息用归一单号、不带变体字符
        var fees = List.of(fee("ϲօde–168", "10.00", "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("9.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("code-168"), "异常信息用归一单号");
        assertFalse(exceptions.get(0).contains("ϲ"), "异常信息不带月形 Sigma");
        assertFalse(exceptions.get(0).contains("օ"), "异常信息不带亚美尼亚同形字");
        assertFalse(exceptions.get(0).contains("–"), "异常信息不带 en dash");
    }

    @Test
    void localSideVariantsAlsoNormalizedBothSides() {
        List<String> exceptions = new ArrayList<>();
        // 本地侧单号带科普特 Ⲟ + em dash、币种带月形 Sigma 形
        // 冒充 C（ϹHF），领星侧标准写法，两侧同口径应 matched
        var fees = List.of(fee("OBS-169", "10.00", "CHF"),
                fee("OBS-170", "10.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-169", new LocalFee(new BigDecimal("10.00"), "ϹHF"),
                "OBS-170", new LocalFee(new BigDecimal("10.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                        exceptions::add);
        assertEquals(2, result.matched(), "本地侧月形 Sigma 币种同口径归一");
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pullLayerUnusedMembersIdentityFreeTextVerbatim() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"ⲟBS‒7",
                 "customerCode":"ϲust֊1",
                 "currency":"ϹHF",
                 "receiver":{"name":"Ⲟhn ϲ","address":"7―Main St"},
                 "items":[{"sku":"օKU⁃2","qty":1,
                           "productName":"ⲟBS gadget ―"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("oBS-7", cmd.externalOrderNo(),
                "拉取层单号小写科普特+figure dash 归一");
        assertEquals("LINGXING:oBS-7", cmd.businessIdentityKey());
        assertEquals("cust-1", cmd.storeCode(),
                "拉取层客户码月形 Sigma+亚美尼亚连字符归一");
        assertEquals("CHF", cmd.declaredCurrency(),
                "拉取层币种月形 Sigma 归一");
        assertEquals("oKU-2", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 小写亚美尼亚+hyphen bullet 归一");
        assertEquals("Ⲟhn ϲ", cmd.recipientName(), "自由文本姓名保留原样");
        assertEquals("7―Main St", cmd.recipientAddress(),
                "自由文本地址保留 horizontal bar 原样");
        assertEquals("ⲟBS gadget ―", cmd.lines().get(0).declaredName());
    }

    @Test
    void genuineSigmaIdentityNotMergedWithLunate() {
        // 真 Σ 单号与 Ϲ 单号归一后仍是两单，不得误合并
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("ΣKU-3", "5.00", "USD"),
                fee("ϹKU-3", "5.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "ΣKU-3", new LocalFee(new BigDecimal("5.00"), "USD"),
                "CKU-3", new LocalFee(new BigDecimal("5.00"), "USD"));
        List<String> queried = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(2, result.ordersCompared(), "真 Σ 与 Ϲ 归一后仍两单");
        assertEquals(2, result.matched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("ΣKU-3", "CKU-3"), queried);
    }
}
