// 文件说明：QA 第190轮黑盒核验深挖一百轮 D-189-01 修复——
// 斜线/反斜线/竖线变体族（⧶⧷╱⧺⧻⧹ 与双竖线 ‖❘❙❚∣∥⎸⎹）
// 归一 '-'，用 Deep100 未用组合交叉验证（未用记号 0610/0654/
// 0E31/17B4 两序贴变体、不可见符 2061/2066/202A 夹变体、
// 边缘位、币种两侧、拉取层）；真斜线/反斜线/竖线保留、
// 真双分隔符不折叠、自由文本保留。只经公开 API。
// 来源：qa/reports/QA核验报告-第189轮-深挖九十九轮黑盒.md。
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

class LingxingConnectorQa190Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void slashBarVariantsAggregateUnusedCombos() {
        // Deep100 聚合用 ⧶/‖/╱/⧹/∥；QA190 交叉其余变体 + 记号/不可见夹写
        String[] v = {
            "OBS\u29F71", "OBS\u0610\u29FA1", "OBS\u29FB\u20611",
            "OBS\u27592", "OBS\u275A\u06542", "OBS\u22232",
            "OBS\u23B83", "OBS\u0E31\u23B93", "OBS-3",
            "OBS\u27584", "OBS\u17B4\u20164", "OBS\u29F6\u202A4"};
        String[] cur = {
            "U\u29F7SD", "U\u0610\u29FASD", "U\u29FB\u2061SD",
            "U\u2759SD", "U\u275A\u0654SD", "U\u2223SD",
            "U\u23B8SD", "U\u0E31\u23B9SD", "U-SD",
            "U\u2758SD", "U\u17B4\u2016SD", "U\u29F6\u202ASD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("3.00"), "U\u29F6SD"),
                "OBS-2", new LocalFee(new BigDecimal("3.00"), "U-SD"),
                "OBS-3", new LocalFee(new BigDecimal("3.00"), "U\u2016SD"),
                "OBS-4", new LocalFee(new BigDecimal("3.00"), "U-SD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(4, r.ordersCompared(), "变体归一后只对照四单");
        assertEquals(4, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(4, look.size(), "查口每单只收归一单号一次");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void variantTableUnusedMarkInvisibleCombos() {
        int[] variants = {0x29F6, 0x29F7, 0x2571, 0x29FA, 0x29FB, 0x29F9,
                0x2016, 0x2758, 0x2759, 0x275A, 0x2223, 0x2225, 0x23B8, 0x23B9};
        for (int cp : variants) {
            String s = new String(Character.toChars(cp));
            String tag = "U+" + Integer.toHexString(cp);
            // 未用记号两序贴变体吸收（Deep100 只用 05B5）
            assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity(
                    "OBS\u0610" + s + "1"), "记号+变体 " + tag);
            assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity(
                    "OBS" + s + "\u06541"), "变体+记号 " + tag);
            // 不可见符夹变体两序透明吸收
            assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity(
                    "OBS\u0E31\u2061" + s + "1"), "记号+不可见+变体 " + tag);
            assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity(
                    "OBS" + s + "\u2066\u17B41"), "变体+不可见+记号 " + tag);
            // 边缘位变体归一、记号边缘吸收
            assertEquals("-OBS1", LingxingOmsClient.normalizeIdentity(s + "OBS1"),
                    "首位变体 " + tag);
            assertEquals("OBS1-", LingxingOmsClient.normalizeIdentity("OBS1" + s),
                    "尾位变体 " + tag);
            assertEquals("-OBS1", LingxingOmsClient.normalizeIdentity(
                    "\u0610" + s + "OBS1"), "记号+首位变体 " + tag);
            // 币种两侧未用组合对称
            assertEquals("U-SD", LingxingFeeReconciliationService
                    .normalizeCurrency("U\u0610" + s + "SD"), "币种记号+变体 " + tag);
            assertEquals("U-SD", LingxingFeeReconciliationService
                    .normalizeCurrency("U" + s + "\u2061SD"), "币种变体+不可见 " + tag);
        }
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u0610\u29FA9", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS-9"));
        assertFalse(ex.get(0).contains("\u29FA"), "异常不含原变体形");
        assertFalse(ex.get(0).contains("\u0610"), "异常不含原组合记号");
    }

    @Test void genuineKeptAndNoCollision() {
        // 真斜线/反斜线/竖线保留，与变体归一形不互撞（未用组合）
        assertEquals("OBS/1", LingxingOmsClient.normalizeIdentity("OBS\u2061/1"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\\\u20661"));
        assertEquals("OBS|1", LingxingOmsClient.normalizeIdentity("OBS\u0610|1"));
        assertNotEquals(LingxingOmsClient.normalizeIdentity("OBS|1"),
                LingxingOmsClient.normalizeIdentity("OBS\u20161"));
        // 真双分隔符保留不折叠；双变体/变体+真形不折叠
        assertEquals("OBS//1", LingxingOmsClient.normalizeIdentity("OBS/\u2061/1"));
        assertEquals("OBS--1", LingxingOmsClient.normalizeIdentity("OBS\u29F7\u27591"));
        assertEquals("OBS-/1", LingxingOmsClient.normalizeIdentity("OBS\u29F6/1"));
        assertEquals("OBS|-1", LingxingOmsClient.normalizeIdentity("OBS|\u20161"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u0610\u29FB8","customerCode":"AS\u23B8\u2061D","currency":"USD",
           "receiver":{"name":"Avi\u29F7Li","address":"9 \u2225Main St"},
           "items":[{"sku":"SKU\u275A1","qty":1,"productName":"gadget\u23B9x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-8", cmd.externalOrderNo(), "拉取层单号记号+变体归一");
        assertEquals("LINGXING:OBS-8", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(), "拉取层客户码竖线变体+不可见归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(), "拉取层 SKU 变体归一");
        assertEquals("Avi\u29F7Li", cmd.recipientName(), "自由文本姓名保留变体原样");
        assertEquals("gadget\u23B9x", cmd.lines().get(0).declaredName());
    }
}
