// 文件说明：QA 第178轮黑盒核验深挖八十八轮 D-177-01 修复——
// 组合附加符号/IPA 喉塞类/卢恩单点/双低线分隔符族归一，用
// Deep88 未用组合交叉验证（未用组合码点、与既往修饰字母/
// prime/弯引号跨族混排、真单 OBS1 不互撞）；真引号与自由
// 文本保留原样。只经公开 API 黑盒验证，不看实现。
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

class LingxingConnectorQa178Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void crossFamilyMixedVariantsAggregate() {
        // Deep88 聚合用了 18 类（0300/0301/0302/0303/0304/0307/
        // 0308/0323/0327/0333/036F/IPA五/16EB/2017）；QA178 用
        // 未用组合码点 0305/0306/030A/0313/0320/0330/0335/0342/
        // 0357/0360，与既往族 ˈ(02C8 八十五轮)/′(2032 八十四轮)/
        // ’(2019 八十四轮)/ʰ(02B0 八十七轮) 跨族混排聚合一单。
        String[] v = {"OBS\u03051", "OBS\u03061", "OBS\u030A1", "OBS\u03131",
                      "OBS\u03201", "OBS\u03301", "OBS\u03351", "OBS\u03421",
                      "OBS\u03571", "OBS\u03601", "OBS\u02C81", "OBS\u20321",
                      "OBS\u20191", "OBS\u02B01", "OBS-1"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String s : v) fees.add(fee(s, "1.00", "USD"));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("15.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(1, r.ordersCompared());
        assertEquals(1, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(List.of("OBS-1"), look, "查口只收归一单号一次");
        assertTrue(ex.isEmpty());
    }

    @Test void genuineOrderNotMergedWithCombiningVariant() {
        // 真单 OBS1 与组合符号变体 OBS\u03001（归一 OBS-1）是
        // 两单，不得互撞（D-177-01 原缺陷）；各自 matched。
        // U+034F 组合连接符维持移除口径：OBS\u034F1 即 OBS1 本单。
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS1", new LocalFee(new BigDecimal("7.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u03001", "3.00", "USD"),
                                   fee("OBS1", "4.00", "USD"),
                                   fee("OBS\u034F1", "3.00", "USD")),
                        no -> { look.add(no);
                                return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(2, r.ordersCompared());
        assertEquals(2, r.matched());
        assertEquals(0, r.mismatched());
        assertTrue(look.containsAll(List.of("OBS-1", "OBS1")));
        assertTrue(ex.isEmpty());
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u03139", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size());
        assertTrue(ex.get(0).contains("OBS-9"));
        assertFalse(ex.get(0).contains("\u0313"), "异常不含原组合符号");
    }

    @Test void currencyBothSides() {
        // 本地侧币种组合符号/IPA/卢恩与领星侧同口径归一；
        // 未用组合 0320/0357、IPA ʡ、双低线各一。
        assertEquals("U-D", LingxingFeeReconciliationService.normalizeCurrency("U\u0320D"));
        assertEquals("U-D", LingxingFeeReconciliationService.normalizeCurrency("U\u02A1D"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u03571"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u20171"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u16EB1"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u030A7","customerCode":"A\u02A22D","currency":"USD",
           "receiver":{"name":"Nin\u0303o Pe\u0301rez","address":"9 \u2017Oak\u16EB Ave"},
           "items":[{"sku":"SKU\u03353","qty":1,"productName":"cafe\u0301 \u0294gadget\u02A0"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-7", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-7", cmd.businessIdentityKey());
        assertEquals("A-2D", cmd.storeCode());
        assertEquals("SKU-3", cmd.lines().get(0).externalSku());
        assertEquals("Nin\u0303o Pe\u0301rez", cmd.recipientName(), "自由文本姓名保留组合重音原样");
        assertEquals("9 \u2017Oak\u16EB Ave", cmd.recipientAddress());
        assertEquals("cafe\u0301 \u0294gadget\u02A0", cmd.lines().get(0).declaredName());
        // 真引号保留（Deep88 已验 '/"/`，QA178 交叉真下划线/斜线/冒号）
        assertEquals("OBS_1", LingxingOmsClient.normalizeIdentity("OBS_1"));
        assertEquals("OBS/1", LingxingOmsClient.normalizeIdentity("OBS/1"));
        assertEquals("OBS:1", LingxingOmsClient.normalizeIdentity("OBS:1"));
    }
}
