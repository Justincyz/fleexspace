// 文件说明：QA 第180轮黑盒核验深挖九十轮 D-179-01 修复——
// 各文字系统组合记号分隔符归一 + Mn/Me/Mc 内部通则，用
// Deep90 未用组合交叉验证（枚举段未用码点、未枚举文字系统
// 通则例跨族混排、真单 OBS1 不互撞、不可见格式符维持
// 移除）；真形与自由文本保留原样。只经公开 API 黑盒验证。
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

class LingxingConnectorQa180Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void crossScriptMixedVariantsAggregate() {
        // Deep90 聚合用了 0591/05BD/064B/065F/0670/0E31/0E3A/
        // 1D165/1D172/17B4/17B5/2CEF/A8E0/10376/FB1E + 通则
        // 093E/A670/0EB1；QA180 用枚举段未用码点 0592/05B0/
        // 064C/0652/0E34/0E38/1D166/2CF0/A8E5/10378，与未枚举
        // 文字系统通则例 09BE（孟加拉 Mc）/0BBE（泰米尔 Mc）/
        // 0F71（藏文 Mn）/102C（缅甸 Mc）/A671（西里尔 Me）/
        // 0DCF（僧伽罗 Mc）/1B35（巴厘 Mc）跨族混排聚合一单。
        String[] v = {"OBS\u05921", "OBS\u05B01", "OBS\u064C1", "OBS\u06521",
                      "OBS\u0E341", "OBS\u0E381", "OBS\uD834\uDD661",
                      "OBS\u2CF01", "OBS\uA8E51", "OBS\uD800\uDF781",
                      "OBS\u09BE1", "OBS\u0BBE1", "OBS\u0F711",
                      "OBS\u102C1", "OBS\uA6711", "OBS\u0DCF1",
                      "OBS\u1B351", "OBS-1"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String s : v) fees.add(fee(s, "1.00", "USD"));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("18.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(1, r.ordersCompared());
        assertEquals(1, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(List.of("OBS-1"), look, "查口只收归一单号一次");
        assertTrue(ex.isEmpty());
    }

    @Test void genuineOrderNotMergedInvisibleKeptRemoved() {
        // 真单 OBS1 与组合记号变体 OBS\u09BE1（归一 OBS-1）两单
        // 不互撞，各自 matched；不可见格式符 FE00（变体选择符）/
        // 180C（蒙古自由变体选择符）/E0021（标签符）/2062（词
        // 连接符）维持移除口径，即 OBS1 本单（Deep90 用了
        // FE0F/E0100/180B/E0020/2060/034F，QA180 交叉未用码点）。
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS1", new LocalFee(new BigDecimal("10.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u09BE1", "3.00", "USD"),
                                   fee("OBS1", "4.00", "USD"),
                                   fee("OBS\uFE001", "2.00", "USD"),
                                   fee("OBS\u180C1", "1.00", "USD"),
                                   fee("OBS\uDB40\uDC211", "1.00", "USD"),
                                   fee("OBS\u20621", "2.00", "USD")),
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
                .reconcile(List.of(fee("OBS\u0F719", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size());
        assertTrue(ex.get(0).contains("OBS-9"));
        assertFalse(ex.get(0).contains("\u0F71"), "异常不含原组合记号");
    }

    @Test void currencyBothSidesAndEdgeMarks() {
        // 本地侧币种组合记号与领星侧同口径归一；未用码点各一。
        assertEquals("U-D", LingxingFeeReconciliationService.normalizeCurrency("U\u0592D"));
        assertEquals("U-D", LingxingFeeReconciliationService.normalizeCurrency("U\uA8E5D"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u0F711"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u102C1"));
        // 通则边缘组合记号维持填充去除（Deep90 用 093E/A670，
        // QA180 交叉 09BE/0F71 未枚举通则例）
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("\u09BEOBS-1\u0F71"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u05927","customerCode":"A\u09BE2D","currency":"USD",
           "receiver":{"name":"Avi\u05B0 Li\u0F71 Na","address":"9 \u064COak\u102C Ave"},
           "items":[{"sku":"SKU\uA8E53","qty":1,"productName":"gadget\u2CF0 \u0BBEx"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-7", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-7", cmd.businessIdentityKey());
        assertEquals("A-2D", cmd.storeCode());
        assertEquals("SKU-3", cmd.lines().get(0).externalSku());
        assertEquals("Avi\u05B0 Li\u0F71 Na", cmd.recipientName(), "自由文本姓名保留组合记号原样");
        assertEquals("9 \u064COak\u102C Ave", cmd.recipientAddress());
        assertEquals("gadget\u2CF0 \u0BBEx", cmd.lines().get(0).declaredName());
        // 真形保留（Deep90 已验 '/"/`，QA180 交叉真下划线/斜线/冒号）
        assertEquals("OBS_1", LingxingOmsClient.normalizeIdentity("OBS_1"));
        assertEquals("OBS/1", LingxingOmsClient.normalizeIdentity("OBS/1"));
        assertEquals("OBS:1", LingxingOmsClient.normalizeIdentity("OBS:1"));
    }
}
