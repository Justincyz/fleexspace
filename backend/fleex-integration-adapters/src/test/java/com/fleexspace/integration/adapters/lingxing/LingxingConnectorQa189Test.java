// 文件说明：QA 第189轮黑盒核验深挖九十九轮 D-188-01 修复——
// 不可见符相邻判定透明、本身维持移除，用 Deep99 未用组合交叉
// 验证（未用不可见符 2061/2066/202A/180E/FFF9/1D173/E0061/
// F8FF/F0000/0379/0080/1160/3164/FFA0/FFFC/2065 与未用记号
// 0610/0654/0E31/17B4/A8E0/2CEF/10376/FB1E、未用分隔符
// 2E0F/20B1/300A/204E 两序与多不可见叠加、边缘两序、币种
// 两侧、拉取层）；内容字符与真双分隔符不纳入、不互撞，
// 自由文本保留。只经公开 API。
// 来源：qa/reports/QA核验报告-第188轮-深挖九十八轮黑盒.md。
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

class LingxingConnectorQa189Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void invisibleTransparentAggregateAsOneOrder() {
        // Deep99 用 05B5/0652 记号 + 3008/20B4/-/_ 分隔符；QA189 交叉
        // 未用记号/未用不可见符/未用分隔符三序混排聚合六单。
        String[] v = {
            "OBS\u0610\u2061\u2E0F1", "OBS\u2E0F\u2066\u06541", "OBS\u2E0F1",
            "OBS\u0E31\u202A\u20B12", "OBS\u20B1\u180E\u17B42", "OBS\u20B12",
            "OBS\uA8E0\uFFF9\u300A3", "OBS\u300A\uD834\uDD73\u2CEF3", "OBS\u300A3",
            "OBS\uDB40\uDC61\uFB1E\u204E4", "OBS\u204E\uF8FF\u06104", "OBS\u204E4",
            "OBS\u0654\uDB80\uDC00-5", "OBS-\u0379\u0E315", "OBS-5",
            "OBS\u17B4\u0080\u1160\u3164\uFFA0\uFFFC\u2065\u30086",
            "OBS\u3008\u2061\u2066\u202A\uA8E06", "OBS\u30086"};
        String[] cur = {
            "U\u0610\u2061\u2E0FSD", "U\u2E0F\u2066\u0654SD", "U\u2E0FSD",
            "U\u0E31\u202A\u20B1SD", "U\u20B1\u180E\u17B4SD", "U\u20B1SD",
            "U\uA8E0\uFFF9\u300ASD", "U\u300A\uD834\uDD73\u2CEFSD", "U\u300ASD",
            "U\uFB1E\uDB40\uDC61\u204ESD", "U\u204E\uF8FF\u0610SD", "U\u204ESD",
            "U\u0654\uDB80\uDC00-SD", "U-\u0379\u0E31SD", "U-SD",
            "U\u17B4\u0080\u3008SD", "U\u3008\u2061\uA8E0SD", "U\u3008SD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS\u2E0F1", new LocalFee(new BigDecimal("3.00"), "U\u2E0FSD"),
                "OBS\u20B12", new LocalFee(new BigDecimal("3.00"), "U\u20B1SD"),
                "OBS\u300A3", new LocalFee(new BigDecimal("3.00"), "U\u300ASD"),
                "OBS\u204E4", new LocalFee(new BigDecimal("3.00"), "U\u204ESD"),
                "OBS-5", new LocalFee(new BigDecimal("3.00"), "U-SD"),
                "OBS\u30086", new LocalFee(new BigDecimal("3.00"), "U\u3008SD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(6, r.ordersCompared(), "不可见符透明吸收后只对照六单");
        assertEquals(6, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(6, look.size(), "查口每单只收归一单号一次");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void invisibleTransparentUnusedCombos() {
        // 未用不可见符全表两序 + 真连字符不生成双连字符
        int[] invis = {0x2061, 0x2062, 0x2063, 0x2066, 0x2067, 0x2068,
                0x2069, 0x206A, 0x206F, 0x202A, 0x202B, 0x202C, 0x202D,
                0x202E, 0x180E, 0xFFF9, 0xFFFA, 0xFFFB, 0x1D173,
                0xE0061, 0xE007F, 0xF8FF, 0xF0000, 0x0379, 0x038B,
                0x0080, 0x007F, 0x009F, 0x1160, 0x3164, 0xFFA0,
                0xFFFC, 0x2065, 0xFFF0};
        for (int cp : invis) {
            String in = new String(Character.toChars(cp));
            String tag = "U+" + Integer.toHexString(cp);
            assertEquals("OBS\u2E0F1",
                    LingxingOmsClient.normalizeIdentity("OBS\u0610" + in + "\u2E0F1"),
                    "记号+不可见 " + tag + "+2E0F 吸收");
            assertEquals("OBS\u2E0F1",
                    LingxingOmsClient.normalizeIdentity("OBS\u2E0F" + in + "\u06541"),
                    "2E0F+不可见 " + tag + "+记号 吸收");
            assertEquals("OBS-1",
                    LingxingOmsClient.normalizeIdentity("OBS\u0E31" + in + "-1"),
                    "记号+不可见 " + tag + "+真连字符不生成双连字符");
            assertEquals("OBS\u20B11",
                    LingxingOmsClient.normalizeIdentity("OBS\u20B1" + in + "\u17B41"),
                    "符号+不可见 " + tag + "+记号 吸收");
        }
        // 记号串内夹不可见符、双记号夹不可见符同口径
        assertEquals("OBS\u30081", LingxingOmsClient.normalizeIdentity(
                "OBS\u0610\u2061\u0654\u2066\u30081"));
        assertEquals("OBS\u30081", LingxingOmsClient.normalizeIdentity(
                "OBS\u3008\u0610\u2061\u06541"));
        // 边缘两序统一，尾部同口径
        assertEquals("\u2E0FOBS1", LingxingOmsClient.normalizeIdentity(
                "\u0610\u2061\u2E0FOBS1"));
        assertEquals("\u2E0FOBS1", LingxingOmsClient.normalizeIdentity(
                "\u2E0F\u2066\u0654OBS1"));
        assertEquals("OBS1\u2E0F", LingxingOmsClient.normalizeIdentity(
                "OBS1\u0E31\u202A\u2E0F"));
        assertEquals("OBS1\u2E0F", LingxingOmsClient.normalizeIdentity(
                "OBS1\u2E0F\u180E\u17B4"));
        // 币种两侧未用组合对称
        assertEquals("U\u2E0FSD", LingxingFeeReconciliationService
                .normalizeCurrency("U\u0610\u2061\u2E0FSD"));
        assertEquals("U\u2E0FSD", LingxingFeeReconciliationService
                .normalizeCurrency("U\u2E0F\u2066\u0654SD"));
        assertEquals("U-SD", LingxingFeeReconciliationService
                .normalizeCurrency("U\u0E31\u202A-SD"));
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u0610\u2061\u2E0F9", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS\u2E0F9"));
        assertFalse(ex.get(0).contains("\u0610"), "异常不含原组合记号");
        assertFalse(ex.get(0).contains("OBS-\u2E0F9"), "异常不含多连字符形");
    }

    @Test void genuineKeptAndNoCollision() {
        // 真双分隔符保留不折叠（透明判定不折叠真形，未用组合）
        assertEquals("OBS\u2E0F\u2E0F1",
                LingxingOmsClient.normalizeIdentity("OBS\u2E0F\u2061\u2E0F1"));
        assertEquals("OBS-\u2E0F1",
                LingxingOmsClient.normalizeIdentity("OBS-\u2066\u2E0F1"));
        assertEquals("OBS--1",
                LingxingOmsClient.normalizeIdentity("OBS-\u202A-1"));
        // 内容字符不纳入吸收：记号+不可见+内容仍生成单个 '-' 不互撞
        assertEquals("OBS-TM1",
                LingxingOmsClient.normalizeIdentity("OBS\u0610\u2061\u21221"));
        assertEquals("OBS-C1",
                LingxingOmsClient.normalizeIdentity("OBS\u0654\u2066\u24B81"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u0E31\u202A1"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u2061\u06101"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
        // 不可见符本身维持移除口径
        assertEquals("OBS\u2E0F1",
                LingxingOmsClient.normalizeIdentity("OBS\u2061\u2E0F\u20661"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u0610\u2061\u2E0F8","customerCode":"AS\u20B1\u2066\u0654D","currency":"USD",
           "receiver":{"name":"Avi\u2061\u0610Li","address":"9 \u2066Main St"},
           "items":[{"sku":"SKU\u0E31\u202A\u204E1","qty":1,"productName":"gadget\u2061\u0610x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u2E0F8", cmd.externalOrderNo(), "拉取层单号不可见符透明吸收");
        assertEquals("LINGXING:OBS\u2E0F8", cmd.businessIdentityKey());
        assertEquals("AS\u20B1D", cmd.storeCode(), "拉取层客户码不可见符透明吸收、符号保留");
        assertEquals("SKU\u204E1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 记号+不可见+204E 吸收");
        assertEquals("Avi\u2061\u0610Li", cmd.recipientName(),
                "自由文本姓名保留不可见符/记号原样");
        assertEquals("gadget\u2061\u0610x", cmd.lines().get(0).declaredName());
    }
}
