// 文件说明：QA 第177轮黑盒核验深挖八十七轮 D-176-01/D-176-02
// 修复——修饰字母分隔符族归一，用 Deep87 未用组合交叉验证
// （跨子族混排、与既往间距克隆符/prime 混排、真字母不误伤）；
// 真引号与自由文本保留原样。D-176-02 试算降级由 Cucumber
// 全量复跑与 Deep87 单元共同实证，本文件只验连接器面。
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

class LingxingConnectorQa177Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void crossFamilyMixedVariantsAggregate() {
        // Deep87 聚合用了 42 类修饰字母；QA177 跨子族混排：
        // 上标字母 ʲʷ、声调条 ˦˨、箭头头 ˯˰、升位冒号 ˸、
        // 间距克隆符 ˘（八十六轮）、prime ′（八十四轮）、
        // 弯引号 ’（八十四轮）、全角连字符 － 聚合一单。
        String[] v = {"OBS\u02B21", "OBS\u02B71", "OBS\u02E61", "OBS\u02E81",
                      "OBS\u02EF1", "OBS\u02F01", "OBS\u02F81", "OBS\u02D81",
                      "OBS\u20321", "OBS\u20191", "OBS\uFF0D1", "OBS-1"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String s : v) fees.add(fee(s, "1.00", "USD"));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("12.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(1, r.ordersCompared());
        assertEquals(1, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(List.of("OBS-1"), look, "查口只收归一单号一次");
        assertTrue(ex.isEmpty());
    }

    @Test void genuineLetterNotMergedWithModifierVariant() {
        // 真字母 h 为合法单号字符：OBSh1 与 OBSʰ1（归一 OBS-1）
        // 是两单，不得互撞；各自 matched。
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBSh1", new LocalFee(new BigDecimal("4.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u02B01", "3.00", "USD"),
                                   fee("OBSh1", "4.00", "USD")),
                        no -> { look.add(no);
                                return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(2, r.ordersCompared());
        assertEquals(2, r.matched());
        assertEquals(0, r.mismatched());
        assertTrue(look.containsAll(List.of("OBS-1", "OBSh1")));
        assertTrue(ex.isEmpty());
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u02E59", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size());
        assertTrue(ex.get(0).contains("OBS-9"));
        assertFalse(ex.get(0).contains("\u02E5"), "异常不含原修饰符");
    }

    @Test void currencyBothSides() {
        // 本地侧币种修饰字母与领星侧同口径归一（两侧对称）；
        // 声调条/上标字母/箭头头各一。
        assertEquals("U-D", LingxingFeeReconciliationService.normalizeCurrency("U\u02E7D"));
        assertEquals("U-D", LingxingFeeReconciliationService.normalizeCurrency("U\u02B3D"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u02F21"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u02FE1"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u02B67","customerCode":"A\u02EA2D","currency":"USD",
           "receiver":{"name":"Wáng Xiǎomíng","address":"9 \u02B3Oak\u02E8 Ave"},
           "items":[{"sku":"SKU\u02F53","qty":1,"productName":"\u02DEgadget\u02DF \u02ECx\u02ED"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-7", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-7", cmd.businessIdentityKey());
        assertEquals("A-2D", cmd.storeCode());
        assertEquals("SKU-3", cmd.lines().get(0).externalSku());
        assertEquals("Wáng Xiǎomíng", cmd.recipientName(), "自由文本姓名保留声调原样");
        assertEquals("9 \u02B3Oak\u02E8 Ave", cmd.recipientAddress());
        assertEquals("\u02DEgadget\u02DF \u02ECx\u02ED", cmd.lines().get(0).declaredName());
        // 真引号保留（Deep87 已验 '/"/`，QA177 交叉真下划线/斜线/冒号）
        assertEquals("OBS_1", LingxingOmsClient.normalizeIdentity("OBS_1"));
        assertEquals("OBS/1", LingxingOmsClient.normalizeIdentity("OBS/1"));
        assertEquals("OBS:1", LingxingOmsClient.normalizeIdentity("OBS:1"));
    }
}
