// 文件说明：QA 第179轮黑盒核验深挖八十九轮 D-178-01 修复——
// 组合附加符号扩展块/半组合符/符号组合符/西里尔组合符/卢恩
// 标点/修饰声调字母分隔符族归一，用 Deep89 未用组合交叉验证
// （未用码点、与既往组合符/修饰符/prime 跨族混排、真单 OBS1
// 不互撞、块外未分配与 U+034F 维持移除）；真引号与自由文本
// 保留原样。只经公开 API 黑盒验证，不看实现。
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

class LingxingConnectorQa179Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void crossFamilyMixedVariantsAggregate() {
        // Deep89 聚合用了 1AB0/1ACE/1ACF/1DC0/1DFF/FE20/FE2F/
        // 20D0/20F0/20FF/0483/0488/0489/16EC/16ED/A700/A71F；
        // QA179 用未用码点 1AB1/1AB5/1DC1/1DCE/FE21/FE26/20D1/
        // 20E5/0484/0485/A701/A710/A71B，与既往族 0300（八十八轮）/
        // 02C8（八十五轮）/2032（八十四轮）跨族混排聚合一单。
        String[] v = {"OBS\u1AB11", "OBS\u1AB51", "OBS\u1DC11", "OBS\u1DCE1",
                      "OBS\uFE211", "OBS\uFE261", "OBS\u20D11", "OBS\u20E51",
                      "OBS\u04841", "OBS\u04851", "OBS\uA7011", "OBS\uA7101",
                      "OBS\uA71B1", "OBS\u03001", "OBS\u02C81", "OBS\u20321",
                      "OBS-1"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String s : v) fees.add(fee(s, "1.00", "USD"));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("17.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(1, r.ordersCompared());
        assertEquals(1, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(List.of("OBS-1"), look, "查口只收归一单号一次");
        assertTrue(ex.isEmpty());
    }

    @Test void genuineOrderNotMergedWithExtensionVariant() {
        // 真单 OBS1 与扩展块变体 OBS\u1AB11（归一 OBS-1）是两单，
        // 不得互撞（D-178-01 原缺陷：变体被移除成 OBS1）；各自
        // matched。块外孤立未分配 U+0378 与 U+034F 维持移除口径，
        // OBS\u03781 / OBS\u034F1 即 OBS1 本单。
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS1", new LocalFee(new BigDecimal("7.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u1AB11", "3.00", "USD"),
                                   fee("OBS1", "4.00", "USD"),
                                   fee("OBS\u03781", "2.00", "USD"),
                                   fee("OBS\u034F1", "1.00", "USD")),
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
                .reconcile(List.of(fee("OBS\uA7109", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size());
        assertTrue(ex.get(0).contains("OBS-9"));
        assertFalse(ex.get(0).contains("\uA710"), "异常不含原声调字母");
    }

    @Test void currencyBothSides() {
        // 本地侧币种扩展块/半组合符/卢恩与领星侧同口径归一；
        // 未用码点 1DCE/FE26/16EC 各一。
        assertEquals("U-D", LingxingFeeReconciliationService.normalizeCurrency("U\u1DCED"));
        assertEquals("U-D", LingxingFeeReconciliationService.normalizeCurrency("U\uFE26D"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u16EC1"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u20E51"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u04851"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\uFE217","customerCode":"A\uA7012D","currency":"USD",
           "receiver":{"name":"Cafe\u1AB1 Li\uFE26 Na","address":"9 \u20D1Oak\u0484 Ave"},
           "items":[{"sku":"SKU\u1DC13","qty":1,"productName":"gadget\u16EC \uA71Bx"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-7", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-7", cmd.businessIdentityKey());
        assertEquals("A-2D", cmd.storeCode());
        assertEquals("SKU-3", cmd.lines().get(0).externalSku());
        assertEquals("Cafe\u1AB1 Li\uFE26 Na", cmd.recipientName(), "自由文本姓名保留组合符原样");
        assertEquals("9 \u20D1Oak\u0484 Ave", cmd.recipientAddress());
        assertEquals("gadget\u16EC \uA71Bx", cmd.lines().get(0).declaredName());
        // 真引号保留（Deep89 已验 '/"/`，QA179 交叉真下划线/斜线/冒号）
        assertEquals("OBS_1", LingxingOmsClient.normalizeIdentity("OBS_1"));
        assertEquals("OBS/1", LingxingOmsClient.normalizeIdentity("OBS/1"));
        assertEquals("OBS:1", LingxingOmsClient.normalizeIdentity("OBS:1"));
    }
}
