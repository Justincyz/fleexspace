// 文件说明：QA 第169轮独立黑盒，核验深挖七十九轮 D-168-01 修复
// （科普特/亚美尼亚/切罗基同形字、斜杠/中点/长破折号分隔符族归一、
// 自由文本保留原样，对照层/拉取层两侧同口径），只经公开 API。
// 来源：QA168 报告 D-168-01。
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

/** QA169：D-168-01 关闭实证（用 Deep79 未用组合交叉验证）。 */
class LingxingConnectorQa169Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void lowercaseCopticAndMixedSeparatorsAggregateMatched() {
        // Deep79 聚合腿未用小写科普特与混合分隔符组合
        String[] variants = {
                "ⲟⲃs-1", "oⲃs⁄1", "ⲟbs・1",
                "oⲃs⸺1", "ⲟⲃs∕1", "obs‧1"};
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
        assertEquals(1, result.ordersCompared(), "小写同形字+分隔符归一后聚合一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("obs-1"), queried, "查口只收到归一单号一次");
    }

    @Test
    void cherokeeArmenianDiffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        // 切罗基 Ꭺ + 亚美尼亚 Ս/ո + 片假名中点，金额差异
        var fees = List.of(fee("ᎪՍո・169", "10.00", "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("9.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("AUn-169"), "异常信息用归一单号");
        assertFalse(exceptions.get(0).contains("Ꭺ"));
        assertFalse(exceptions.get(0).contains("Ս"));
        assertFalse(exceptions.get(0).contains("・"));
    }

    @Test
    void localSideCopticCurrencyAlsoNormalized() {
        List<String> exceptions = new ArrayList<>();
        // 本地侧币种科普特 Ⲥ 冒充 C、切罗基 Ꮋ 冒充 H
        var fees = List.of(fee("OBS-171", "10.00", "CHF"),
                fee("OBS-172", "10.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-171", new LocalFee(new BigDecimal("10.00"), "ⲤᎻF"),
                "OBS-172", new LocalFee(new BigDecimal("10.00"), "ՍSD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                        exceptions::add);
        assertEquals(2, result.matched(), "本地侧同形字币种同口径归一");
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pullLayerUnusedMembersIdentityFreeTextVerbatim() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"ᎠBՏ⸻8",
                 "customerCode":"Ⲥust⁄2",
                 "currency":"ⲤᎻF",
                 "receiver":{"name":"Ꭺnn Ս","address":"8・Main St"},
                 "items":[{"sku":"ᏀKU∕3","qty":1,
                           "productName":"ⲀBS gadget ⸺"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("DBS-8", cmd.externalOrderNo(),
                "拉取层单号切罗基/亚美尼亚+长破折号归一");
        assertEquals("LINGXING:DBS-8", cmd.businessIdentityKey());
        assertEquals("Cust-2", cmd.storeCode(),
                "拉取层客户码科普特+斜杠归一");
        assertEquals("CHF", cmd.declaredCurrency(),
                "拉取层币种科普特/切罗基归一");
        assertEquals("GKU-3", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 切罗基+除号归一");
        assertEquals("Ꭺnn Ս", cmd.recipientName(), "自由文本姓名保留原样");
        assertEquals("8・Main St", cmd.recipientAddress(),
                "自由文本地址保留片假名中点原样");
        assertEquals("ⲀBS gadget ⸺", cmd.lines().get(0).declaredName());
    }

    @Test
    void genuineNonLatinIdentityNotMerged() {
        // 无同形字亚美尼亚 Ժ 单号与归一后 D 单号仍两单
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("ԺKU-4", "5.00", "USD"),
                fee("ᎠKU-4", "5.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "ԺKU-4", new LocalFee(new BigDecimal("5.00"), "USD"),
                "DKU-4", new LocalFee(new BigDecimal("5.00"), "USD"));
        List<String> queried = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(2, result.ordersCompared());
        assertEquals(2, result.matched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("ԺKU-4", "DKU-4"), queried);
    }
}
