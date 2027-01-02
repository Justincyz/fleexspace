// 文件说明：深挖九十四轮回归测试，验证 QA183 缺陷 D-183-01 修复——
// 小分号 U+FE54、全角引号 U+FF02、小反斜线 U+FE68 单独作分隔符
// 经 NFKC 归一真形保留，但组合记号贴其前后时吸收判定未覆盖、
// 多生成一个 '-' 拆单；并裁定其余标点族（# $ % & * + < > = @
// [ ] { } ! ? ( ) ^ 等真形与全角/小形）纳入分隔符族吸收口径、
// 本身保留原样（同深挖九十三轮逗号族裁定）。自由文本保留原样。
// 来源：qa/reports/QA核验报告-第183轮-深挖九十三轮黑盒.md。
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
 * 深挖九十四轮：QA183 缺陷 D-183-01 修复。
 * 小分号 U+FE54（NFKC→;）、全角引号 U+FF02（NFKC→"）、
 * 小反斜线 U+FE68（NFKC→\）单独作分隔符归一真形保留，但
 * 组合记号贴其前后时吸收判定看原码点未命中、多生成一个
 * '-'（OBS\u05B0\uFE541→OBS-;1、OBS\uFE54\u05B01→OBS;-1，
 * 引号/反斜线同型），与单分隔符写法拆单；同族全角/小形
 * 真分隔符贴记号均正确吸收，唯此三符漏判。
 * 标点族裁定：# $ % & * + < > = @ [ ] { } ! ? ( ) ^ 等
 * 为合法单号字符保留原样（与真句点/分号/逗号同口径），
 * 但纳入分隔符族吸收口径——记号贴其真形/全角形/小形
 * 前后整串吸收不另生成 '-'，不再生成 OBS-#1 类形；
 * 全角/小形经 NFKC 归一真形。真双标点保留不折叠；
 * 自由文本保留原样。
 */
class LingxingDeep94Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void markAdjacentSmallFormsAggregateAsOneOrder() {
        // QA183 探针：记号贴 FE54/FF02/FE68 两序与单分隔符同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
                fee("OBS\u05B0\uFE541", "1.00", "U\u05B0\uFE54SD"),
                fee("OBS\uFE54\u05B01", "1.00", "U\uFE54\u05B0SD"),
                fee("OBS\u05B0\uFF021", "1.00", "U\u05B0\uFF02SD"),
                fee("OBS\uFF02\u05B01", "1.00", "U\uFF02\u05B0SD"),
                fee("OBS\u05B0\uFE681", "1.00", "U\u05B0\uFE68SD"),
                fee("OBS\uFE68\u05B01", "1.00", "U\uFE68\u05B0SD"),
                fee("OBS\uFE541", "1.00", "U;SD"));
        // 三种分隔符归一后为三单（; / " / \），各自聚合不拆单
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS;1", new LocalFee(new BigDecimal("3.00"), "U;SD"),
                "OBS\"1", new LocalFee(new BigDecimal("2.00"), "U\"SD"),
                "OBS\\1", new LocalFee(new BigDecimal("2.00"), "U\\SD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(3, result.ordersCompared(), "小形贴记号吸收后只对照三单");
        assertEquals(3, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(3, lookedUp.size(), "查口每单只收归一单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void markAbsorbedBySmallFormsAndPunctuationFamily() {
        // 小形/全角三符两序吸收、双记号串同口径，币种两侧对称
        assertEquals("OBS;1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFE541"));
        assertEquals("OBS;1", LingxingOmsClient.normalizeIdentity("OBS\uFE54\u05B01"));
        assertEquals("OBS\"1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFF021"));
        assertEquals("OBS\"1", LingxingOmsClient.normalizeIdentity("OBS\uFF02\u05B01"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFE681"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\uFE68\u05B01"));
        assertEquals("OBS;1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u0652\uFE541"));
        assertEquals("U;SD", LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\uFE54SD"));
        // 标点族裁定：纳入吸收口径、本身保留（真形）
        for (char p : "!#$%&()*+<=>?@[]^{}".toCharArray()) {
            assertEquals("OBS" + p + "1",
                    LingxingOmsClient.normalizeIdentity("OBS\u05B0" + p + "1"),
                    "记号贴真标点 " + p + " 前吸收");
            assertEquals("OBS" + p + "1",
                    LingxingOmsClient.normalizeIdentity("OBS" + p + "\u05B01"),
                    "记号贴真标点 " + p + " 后吸收");
        }
        // 全角形经 NFKC 归一真形、吸收判定同覆盖
        int[] fullwidth = {0xFF01, 0xFF03, 0xFF04, 0xFF05, 0xFF06, 0xFF08,
                0xFF09, 0xFF0A, 0xFF0B, 0xFF1C, 0xFF1D, 0xFF1E, 0xFF1F,
                0xFF20, 0xFF3B, 0xFF3D, 0xFF3E, 0xFF5B, 0xFF5D};
        String genuine = "!#$%&()*+<=>?@[]^{}";
        for (int i = 0; i < fullwidth.length; i++) {
            String fw = new String(Character.toChars(fullwidth[i]));
            assertEquals("OBS" + genuine.charAt(i) + "1",
                    LingxingOmsClient.normalizeIdentity("OBS\u05B0" + fw + "1"),
                    "记号贴全角标点 U+" + Integer.toHexString(fullwidth[i]) + " 前吸收");
            assertEquals("OBS" + genuine.charAt(i) + "1",
                    LingxingOmsClient.normalizeIdentity("OBS" + fw + "\u05B01"),
                    "记号贴全角标点 U+" + Integer.toHexString(fullwidth[i]) + " 后吸收");
        }
        // 小形经 NFKC 归一真形、吸收判定同覆盖
        int[] small = {0xFE56, 0xFE57, 0xFE59, 0xFE5A, 0xFE5B, 0xFE5C,
                0xFE5F, 0xFE60, 0xFE61, 0xFE62, 0xFE64, 0xFE65, 0xFE66,
                0xFE69, 0xFE6A, 0xFE6B};
        String smallGenuine = "?!(){}#&*+<>=$%@";
        for (int i = 0; i < small.length; i++) {
            String sm = new String(Character.toChars(small[i]));
            assertEquals("OBS" + smallGenuine.charAt(i) + "1",
                    LingxingOmsClient.normalizeIdentity("OBS\u05B0" + sm + "1"),
                    "记号贴小标点 U+" + Integer.toHexString(small[i]) + " 前吸收");
            assertEquals("OBS" + smallGenuine.charAt(i) + "1",
                    LingxingOmsClient.normalizeIdentity("OBS" + sm + "\u05B01"),
                    "记号贴小标点 U+" + Integer.toHexString(small[i]) + " 后吸收");
        }
        // 币种侧标点族同口径
        assertEquals("U#SD", LingxingFeeReconciliationService.normalizeCurrency("U\u05B0#SD"));
        assertEquals("U#SD", LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\uFF03SD"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B0\uFE549", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS;9"));
        assertFalse(exceptions.get(0).contains("\u05B0"), "异常不含原组合记号");
        assertFalse(exceptions.get(0).contains("OBS-;9"), "异常不含多连字符形");
    }

    @Test
    void genuinePunctuationKeptAndNoCollision() {
        // 真标点保留原样，真双标点不折叠
        assertEquals("OBS#1", LingxingOmsClient.normalizeIdentity("OBS#1"));
        assertEquals("OBS##1", LingxingOmsClient.normalizeIdentity("OBS##1"));
        assertEquals("OBS;1", LingxingOmsClient.normalizeIdentity("OBS;1"));
        assertEquals("OBS\"1", LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\\1"));
        // 小形/全角单独归一真形，与真单 OBS1 不互撞
        assertEquals("OBS;1", LingxingOmsClient.normalizeIdentity("OBS\uFE541"));
        assertEquals("OBS\"1", LingxingOmsClient.normalizeIdentity("OBS\uFF021"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\uFE681"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
        // 全角字母 B（U+FF22）为内容字符非分隔符：记号贴其前
        // 仍生成单个 '-'，不被吸收误撞 OBSB1
        assertEquals("OBS-B1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFF221"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u05B0\uFE548","customerCode":"AS\u05B0#D","currency":"USD",
           "receiver":{"name":"Avi\uFE54\u05B0Li","address":"9 \uFF02Main St"},
           "items":[{"sku":"SKU\u05B0\uFF03 1","qty":1,"productName":"gadget\uFE68\u05B0x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS;8", cmd.externalOrderNo(), "拉取层单号记号贴小分号吸收");
        assertEquals("LINGXING:OBS;8", cmd.businessIdentityKey());
        assertEquals("AS#D", cmd.storeCode(), "拉取层客户码记号贴标点吸收、标点保留");
        assertEquals("SKU# 1", cmd.lines().get(0).externalSku(), "拉取层 SKU 记号贴全角井号吸收");
        assertEquals("Avi\uFE54\u05B0Li", cmd.recipientName(), "自由文本姓名保留小分号/记号原样");
        assertEquals("9 \uFF02Main St", cmd.recipientAddress());
        assertEquals("gadget\uFE68\u05B0x", cmd.lines().get(0).declaredName());
    }
}
