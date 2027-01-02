// 文件说明：深挖九十七轮回归测试，验证 QA186 缺陷 D-186-01 修复——
// 其余符号族（货币符 ₱₴₸₼₾、数学符 ∀∃∅∈∏∫∂∇∝∠∧∨∩∪⊂⊃⊆⊇
// ⊕⊗⊥⋯、箭头 ↖↗↘↙↩↪⇐⇑⇓⇔⤴⤵⬅⬆⬇、装饰符 ✂✉✏✒✖✚✜✝✠✡✢✣✤✥✦✧✩✪✈、
// 几何符 ■□▲△◆◇○●◎⬛⬜⭐⭕、杂项符 ☀☁☂☃☎☔☕☢☦☪☮☯☸☺♀♂♞♨♻♿⚓⚖⚙⚠⚡⚪⚫⚽⚾⛄⛅⛎
// ⛏⛔⛩⛪⛲⛳⛵⛺⛽、技术符 ⌘⌀⌚⏰⏩⏪⏫⏬⏭⏮⏱⏲⏳⏸⏹⏺⏻⏼⏽⏾⏿、〰〽㊗㊙）
// 单独作分隔符保留原样，但组合记号贴其前后时吸收判定未覆盖、
// 多生成一个 '-' 拆单；裁定按 Unicode 通用类别 S 类符号族通则
// （Sm 数学/Sc 货币/Sk 修饰/So 其余符号）纳入吸收口径、本身
// 保留真形，免逐族枚举；〰 U+3030（Pd）/〽 U+303D（Po）非 S 类
// 显式补入。NFKC 分解含 ASCII 字母数字者（™№Ⓐⓐ℃㎡ªº 等）
// 为内容字符不纳入吸收；不可见符号（U+FFFD 等）维持移除口径
// 不吸收，免与真单互撞。自由文本保留原样。
// 来源：qa/reports/QA核验报告-第186轮-深挖九十六轮黑盒.md。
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

/**
 * 深挖九十七轮：QA186 缺陷 D-186-01 修复。
 * 其余符号族单独作分隔符保留原样，但组合记号贴其前后时吸收
 * 判定未覆盖、多生成一个 '-'（OBS\u05B0₱1→OBS-₱1、
 * OBS₱\u05B01→OBS₱-1 类形），与单分隔符写法拆单；₹₽₩₿₺
 * 已吸收而其余货币符未吸收、∑√∞≈≠≤≥ 已吸收而其余数学符
 * 未吸收、☆✔✗♥♠♣♦♪ 已吸收而其余装饰/几何/杂项符未吸收、
 * ←↑↓↔⇒ 已吸收而其余箭头未吸收，口径不一致。
 * 裁定：按 Unicode 通用类别 S 类符号族通则（Sm/Sc/Sk/So）
 * 纳入分隔符族吸收口径、本身保留真形——记号贴其前后整串
 * 吸收不另生成 '-'，免逐族枚举；〰 U+3030/〽 U+303D 非 S 类
 * 显式补入；㊗㊙ 经 NFKC 归一祝/秘、吸收判定同覆盖。
 * NFKC 分解含 ASCII 字母数字者（™№Ⓐⓐ℃㎡ªº 等）为内容
 * 字符不纳入，记号贴其前仍生成单个 '-' 不互撞；不可见符号
 * U+FFFD 维持移除口径不吸收；真双符号保留不折叠；
 * 自由文本保留原样。
 */
class LingxingDeep97Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void markAdjacentSymbolsAggregateAsOneOrder() {
        // QA186 探针：记号贴 ₱/∀/↖/✂/■/☀ 两序与单分隔符同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
                fee("OBS\u05B0\u20B11", "1.00", "U\u05B0\u20B1SD"),
                fee("OBS\u20B1\u05B01", "1.00", "U\u20B1\u05B0SD"),
                fee("OBS\u20B11", "1.00", "U\u20B1SD"),
                fee("OBS\u05B0\u22002", "1.00", "USD"),
                fee("OBS\u2200\u05B02", "1.00", "USD"),
                fee("OBS\u22002", "1.00", "USD"),
                fee("OBS\u05B0\u21963", "1.00", "USD"),
                fee("OBS\u2196\u05B03", "1.00", "USD"),
                fee("OBS\u21963", "1.00", "USD"),
                fee("OBS\u05B0\u27024", "1.00", "USD"),
                fee("OBS\u2702\u05B04", "1.00", "USD"),
                fee("OBS\u27024", "1.00", "USD"),
                fee("OBS\u05B0\u25A05", "1.00", "USD"),
                fee("OBS\u25A0\u05B05", "1.00", "USD"),
                fee("OBS\u25A05", "1.00", "USD"),
                fee("OBS\u05B0\u26006", "1.00", "USD"),
                fee("OBS\u2600\u05B06", "1.00", "USD"),
                fee("OBS\u26006", "1.00", "USD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS\u20B11", new LocalFee(new BigDecimal("3.00"), "U\u20B1SD"),
                "OBS\u22002", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS\u21963", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS\u27024", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS\u25A05", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS\u26006", new LocalFee(new BigDecimal("3.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(6, result.ordersCompared(), "符号贴记号吸收后只对照六单");
        assertEquals(6, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(6, lookedUp.size(), "查口每单只收归一单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void markAbsorbedBySymbolCategoryRule() {
        // QA186 探针全表两序吸收（S 类通则，〰〽 显式补入）
        int[] symbols = {
                0x20B1, 0x20B4, 0x20B8, 0x20BC, 0x20BE,
                0x2200, 0x2203, 0x2205, 0x2208, 0x220F, 0x222B, 0x2202,
                0x2207, 0x221D, 0x2220, 0x2227, 0x2228, 0x2229, 0x222A,
                0x2282, 0x2283, 0x2286, 0x2287, 0x2295, 0x2297, 0x22A5,
                0x22EF,
                0x2196, 0x2197, 0x2198, 0x2199, 0x21A9, 0x21AA, 0x21D0,
                0x21D1, 0x21D3, 0x21D4, 0x2934, 0x2935, 0x2B05, 0x2B06,
                0x2B07,
                0x2702, 0x2709, 0x270F, 0x2712, 0x2716, 0x271A, 0x271C,
                0x271D, 0x2720, 0x2721, 0x2722, 0x2723, 0x2724, 0x2725,
                0x2726, 0x2727, 0x2729, 0x272A, 0x2708,
                0x25A0, 0x25A1, 0x25B2, 0x25B3, 0x25C6, 0x25C7, 0x25CB,
                0x25CF, 0x25CE, 0x2B1B, 0x2B1C, 0x2B50, 0x2B55,
                0x2600, 0x2601, 0x2602, 0x2603, 0x260E, 0x2614, 0x2615,
                0x2622, 0x2626, 0x262A, 0x262E, 0x262F, 0x2638, 0x263A,
                0x2640, 0x2642, 0x265E, 0x2668, 0x267B, 0x267F, 0x2693,
                0x2696, 0x2699, 0x26A0, 0x26A1, 0x26AA, 0x26AB, 0x26BD,
                0x26BE, 0x26C4, 0x26C5, 0x26CE, 0x26CF, 0x26D4, 0x26E9,
                0x26EA, 0x26F2, 0x26F3, 0x26F5, 0x26FA, 0x26FD,
                0x2318, 0x2300, 0x231A, 0x23F0, 0x23E9, 0x23EA, 0x23EB,
                0x23EC, 0x23ED, 0x23EE, 0x23F1, 0x23F2, 0x23F3, 0x23F8,
                0x23F9, 0x23FA, 0x23FB, 0x23FC, 0x23FD, 0x23FE, 0x23FF,
                0x3030, 0x303D};
        for (int cp : symbols) {
            String sym = new String(Character.toChars(cp));
            assertEquals("OBS" + sym + "1",
                    LingxingOmsClient.normalizeIdentity("OBS\u05B0" + sym + "1"),
                    "记号贴符号 U+" + Integer.toHexString(cp) + " 前吸收");
            assertEquals("OBS" + sym + "1",
                    LingxingOmsClient.normalizeIdentity("OBS" + sym + "\u05B01"),
                    "记号贴符号 U+" + Integer.toHexString(cp) + " 后吸收");
        }
        // ㊗㊙ 经 NFKC 归一祝/秘、吸收判定同覆盖
        assertEquals("OBS\u795D1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0\u32971"));
        assertEquals("OBS\u795D1",
                LingxingOmsClient.normalizeIdentity("OBS\u3297\u05B01"));
        assertEquals("OBS\u79D81",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0\u32991"));
        assertEquals("OBS\u79D81",
                LingxingOmsClient.normalizeIdentity("OBS\u3299\u05B01"));
        // 双记号串同口径，币种两侧对称
        assertEquals("OBS\u20B11",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0\u0652\u20B11"));
        assertEquals("U\u20B1SD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\u20B1SD"));
        assertEquals("U\u20B1SD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u20B1\u05B0SD"));
        assertEquals("U\u2200SD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\u2200SD"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B0\u20B19", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS\u20B19"));
        assertFalse(exceptions.get(0).contains("\u05B0"), "异常不含原组合记号");
        assertFalse(exceptions.get(0).contains("OBS-\u20B19"), "异常不含多连字符形");
    }

    @Test
    void genuineSymbolsKeptAndNoCollision() {
        // 真符号保留原样，真双符号不折叠
        assertEquals("OBS\u20B11", LingxingOmsClient.normalizeIdentity("OBS\u20B11"));
        assertEquals("OBS\u20B1\u20B11",
                LingxingOmsClient.normalizeIdentity("OBS\u20B1\u20B11"));
        assertEquals("OBS\u22001", LingxingOmsClient.normalizeIdentity("OBS\u22001"));
        assertEquals("OBS\u30301", LingxingOmsClient.normalizeIdentity("OBS\u30301"));
        // NFKC 分解含 ASCII 字母数字者为内容字符不纳入吸收：
        // 记号贴其前仍生成单个 '-'，不被吸收误撞
        assertEquals("OBS-TM1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u21221"));
        assertEquals("OBS-No1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u21161"));
        assertEquals("OBS-A1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u24B61"));
        assertEquals("OBS-a1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u24D01"));
        assertEquals("OBS-\u00B0C1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0\u21031"));
        assertEquals("OBS-m21", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u33A11"));
        assertEquals("OBS-a1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u00AA1"));
        // 不可见符号 U+FFFD 维持移除口径不吸收，与真单 OBS1 不互撞
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFFFD1"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\uFFFD\u05B01"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u05B0\u20B18","customerCode":"AS\u05B0\u2200D","currency":"USD",
           "receiver":{"name":"Avi\u20B1\u05B0Li","address":"9 \u2600Main St"},
           "items":[{"sku":"SKU\u05B0\u3030 1","qty":1,"productName":"gadget\u2196\u05B0x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u20B18", cmd.externalOrderNo(), "拉取层单号记号贴符号吸收");
        assertEquals("LINGXING:OBS\u20B18", cmd.businessIdentityKey());
        assertEquals("AS\u2200D", cmd.storeCode(), "拉取层客户码记号贴符号吸收、符号保留");
        assertEquals("SKU\u3030 1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 记号贴 〰 吸收");
        assertEquals("Avi\u20B1\u05B0Li", cmd.recipientName(), "自由文本姓名保留符号/记号原样");
        assertEquals("9 \u2600Main St", cmd.recipientAddress());
        assertEquals("gadget\u2196\u05B0x", cmd.lines().get(0).declaredName());
    }
}
