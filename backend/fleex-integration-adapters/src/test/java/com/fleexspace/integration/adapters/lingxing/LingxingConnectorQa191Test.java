// 文件说明：QA 第191轮黑盒核验深挖一百零一轮 D-190-01 修复——
// 斜线/竖线同族残余变体（⫽⫻∤∦⏐⎮ǀǁǂ╳）归一 '-'，用 Deep101
// 未用组合交叉验证（未用记号 0610/0654/0E31/17B4 两序贴变体、
// 不可见符 2061/2066/202A 夹变体、边缘位、币种两侧、拉取层）；
// 真斜线/反斜线/竖线保留、真双分隔符不折叠、自由文本保留。
// 只经公开 API。来源：qa/reports/QA核验报告-第190轮-深挖一百轮黑盒.md。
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

class LingxingConnectorQa191Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void residualVariantsAggregateUnusedCombos() {
        // Deep101 聚合用 ⫽/∦/ǀ/╳/⏐ 裸形；QA191 交叉其余变体 + 记号/不可见夹写
        String[] v = {
            "OBS\u2AFB1", "OBS\u0610\u22241", "OBS\u23AE\u20611",
            "OBS\u01C12", "OBS\u01C2\u06542", "OBS\u25732",
            "OBS\u0E31\u2AFD3", "OBS\u2226\u20663", "OBS-3",
            "OBS\u17B4\u01C04", "OBS\u23D0\u202A4", "OBS\u2AFB4"};
        String[] cur = {
            "U\u2AFBSD", "U\u0610\u2224SD", "U\u23AE\u2061SD",
            "U\u01C1SD", "U\u01C2\u0654SD", "U\u2573SD",
            "U\u0E31\u2AFDSD", "U\u2226\u2066SD", "U-SD",
            "U\u17B4\u01C0SD", "U\u23D0\u202ASD", "U\u2AFBSD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("3.00"), "U\u2AFDSD"),
                "OBS-2", new LocalFee(new BigDecimal("3.00"), "U-SD"),
                "OBS-3", new LocalFee(new BigDecimal("3.00"), "U\u01C1SD"),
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
        int[] variants = {0x2AFD, 0x2AFB, 0x2224, 0x2226, 0x23D0,
                0x23AE, 0x01C0, 0x01C1, 0x01C2, 0x2573};
        for (int cp : variants) {
            String s = new String(Character.toChars(cp));
            String tag = "U+" + Integer.toHexString(cp);
            // 未用记号两序贴变体吸收（Deep101 只用 05B5）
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
                .reconcile(List.of(fee("OBS\u0610\u2AFB9", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS-9"));
        assertFalse(ex.get(0).contains("\u2AFB"), "异常不含原变体形");
        assertFalse(ex.get(0).contains("\u0610"), "异常不含原组合记号");
    }

    @Test void genuineKeptAndNoCollision() {
        // 真斜线/反斜线/竖线保留，与变体归一形不互撞（未用组合）
        assertEquals("OBS/1", LingxingOmsClient.normalizeIdentity("OBS\u2061/1"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\\\u20661"));
        assertEquals("OBS|1", LingxingOmsClient.normalizeIdentity("OBS\u0610|1"));
        assertNotEquals(LingxingOmsClient.normalizeIdentity("OBS|1"),
                LingxingOmsClient.normalizeIdentity("OBS\u01C01"));
        assertNotEquals(LingxingOmsClient.normalizeIdentity("OBS/1"),
                LingxingOmsClient.normalizeIdentity("OBS\u2AFB1"));
        // 真双分隔符保留不折叠；双变体/变体+真形不折叠
        assertEquals("OBS//1", LingxingOmsClient.normalizeIdentity("OBS/\u2061/1"));
        assertEquals("OBS--1", LingxingOmsClient.normalizeIdentity("OBS\u2AFB\u01C11"));
        assertEquals("OBS-/1", LingxingOmsClient.normalizeIdentity("OBS\u2224/1"));
        assertEquals("OBS|-1", LingxingOmsClient.normalizeIdentity("OBS|\u23D01"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u0610\u2AFB8","customerCode":"AS\u23AE\u2061D","currency":"USD",
           "receiver":{"name":"Avi\u2224Li","address":"9 \u01C1Main St"},
           "items":[{"sku":"SKU\u25731","qty":1,"productName":"gadget\u01C2x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-8", cmd.externalOrderNo(), "拉取层单号记号+变体归一");
        assertEquals("LINGXING:OBS-8", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(), "拉取层客户码竖线变体+不可见归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(), "拉取层 SKU 变体归一");
        assertEquals("Avi\u2224Li", cmd.recipientName(), "自由文本姓名保留变体原样");
        assertEquals("gadget\u01C2x", cmd.lines().get(0).declaredName());
    }
}
