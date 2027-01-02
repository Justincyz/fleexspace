// 文件说明：深挖九十五轮回归测试，验证 QA184 缺陷 D-184-01 修复——
// 符号族（©®°±×÷§¶†‡‰€£¥¢、全角货币符 U+FFE0/FFE1/FFE5、
// ★✓→、倒问号 U+00BF/倒叹号 U+00A1）单独作分隔符保留原样，
// 但组合记号贴其前后时吸收判定未覆盖、多生成一个 '-' 拆单；
// 裁定符号族纳入分隔符族吸收口径、本身保留真形（全角货币符
// 经 NFKC 归一 ¢£¥），同深挖九十三/九十四轮逗号/标点族裁定。
// 自由文本保留原样。
// 来源：qa/reports/QA核验报告-第184轮-深挖九十四轮黑盒.md。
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
 * 深挖九十五轮：QA184 缺陷 D-184-01 修复。
 * 符号族 © U+00A9/® U+00AE/° U+00B0/± U+00B1/× U+00D7/
 * ÷ U+00F7/§ U+00A7/¶ U+00B6/† U+2020/‡ U+2021/‰ U+2030/
 * € U+20AC/£ U+00A3/¥ U+00A5/¢ U+00A2 与全角货币符
 * U+FFE0/FFE1/FFE5、★ U+2605/✓ U+2713/→ U+2192、倒问号
 * U+00BF/倒叹号 U+00A1 单独作分隔符保留原样（全角货币符
 * NFKC 归一 ¢£¥），但组合记号贴其前后时吸收判定未覆盖、
 * 多生成一个 '-'（OBS\u05B0©1→OBS-©1、OBS©\u05B01→
 * OBS©-1），与单分隔符写法拆单；倒问号/倒叹号与全角
 * 问号 U+FF1F 已吸收口径不一致。
 * 裁定：符号族纳入分隔符族吸收口径、本身保留真形——记号
 * 贴其前后整串吸收不另生成 '-'；真双符号保留不折叠；
 * 自由文本保留原样。
 */
class LingxingDeep95Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void markAdjacentSymbolsAggregateAsOneOrder() {
        // QA184 探针：记号贴 ©/€/★/¿ 两序与单分隔符同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
                fee("OBS\u05B0\u00A91", "1.00", "U\u05B0\u00A9SD"),
                fee("OBS\u00A9\u05B01", "1.00", "U\u00A9\u05B0SD"),
                fee("OBS\u00A91", "1.00", "U\u00A9SD"),
                fee("OBS\u05B0\u20AC2", "1.00", "USD"),
                fee("OBS\u20AC\u05B02", "1.00", "USD"),
                fee("OBS\u20AC2", "1.00", "USD"),
                fee("OBS\u05B0\u26053", "1.00", "USD"),
                fee("OBS\u2605\u05B03", "1.00", "USD"),
                fee("OBS\u26053", "1.00", "USD"),
                fee("OBS\u05B0\u00BF4", "1.00", "USD"),
                fee("OBS\u00BF\u05B04", "1.00", "USD"),
                fee("OBS\u00BF4", "1.00", "USD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS\u00A91", new LocalFee(new BigDecimal("3.00"), "U\u00A9SD"),
                "OBS\u20AC2", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS\u26053", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS\u00BF4", new LocalFee(new BigDecimal("3.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(4, result.ordersCompared(), "符号贴记号吸收后只对照四单");
        assertEquals(4, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(4, lookedUp.size(), "查口每单只收归一单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void markAbsorbedBySymbolFamily() {
        // 符号族全表两序吸收、双记号串同口径，币种两侧对称
        int[] symbols = {0x00A9, 0x00AE, 0x00B0, 0x00B1, 0x00D7, 0x00F7,
                0x00A7, 0x00B6, 0x2020, 0x2021, 0x2030, 0x20AC, 0x00A3,
                0x00A5, 0x00A2, 0x2605, 0x2713, 0x2192, 0x00BF, 0x00A1};
        for (int cp : symbols) {
            String sym = new String(Character.toChars(cp));
            assertEquals("OBS" + sym + "1",
                    LingxingOmsClient.normalizeIdentity("OBS\u05B0" + sym + "1"),
                    "记号贴符号 U+" + Integer.toHexString(cp) + " 前吸收");
            assertEquals("OBS" + sym + "1",
                    LingxingOmsClient.normalizeIdentity("OBS" + sym + "\u05B01"),
                    "记号贴符号 U+" + Integer.toHexString(cp) + " 后吸收");
        }
        // 全角货币符经 NFKC 归一 ¢£¥、吸收判定同覆盖
        int[] fullwidth = {0xFFE0, 0xFFE1, 0xFFE5};
        String genuine = "\u00A2\u00A3\u00A5";
        for (int i = 0; i < fullwidth.length; i++) {
            String fw = new String(Character.toChars(fullwidth[i]));
            assertEquals("OBS" + genuine.charAt(i) + "1",
                    LingxingOmsClient.normalizeIdentity("OBS\u05B0" + fw + "1"),
                    "记号贴全角货币符 U+" + Integer.toHexString(fullwidth[i]) + " 前吸收");
            assertEquals("OBS" + genuine.charAt(i) + "1",
                    LingxingOmsClient.normalizeIdentity("OBS" + fw + "\u05B01"),
                    "记号贴全角货币符 U+" + Integer.toHexString(fullwidth[i]) + " 后吸收");
        }
        assertEquals("OBS\u00A91",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0\u0652\u00A91"));
        // 币种侧符号族同口径
        assertEquals("U\u20ACSD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\u20ACSD"));
        assertEquals("U\u20ACSD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u20AC\u05B0SD"));
        assertEquals("U\u00A3SD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\uFFE1SD"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B0\u00A99", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS\u00A99"));
        assertFalse(exceptions.get(0).contains("\u05B0"), "异常不含原组合记号");
        assertFalse(exceptions.get(0).contains("OBS-\u00A99"), "异常不含多连字符形");
    }

    @Test
    void genuineSymbolsKeptAndNoCollision() {
        // 真符号保留原样，真双符号不折叠
        assertEquals("OBS\u00A91", LingxingOmsClient.normalizeIdentity("OBS\u00A91"));
        assertEquals("OBS\u00A9\u00A91",
                LingxingOmsClient.normalizeIdentity("OBS\u00A9\u00A91"));
        assertEquals("OBS\u20AC1", LingxingOmsClient.normalizeIdentity("OBS\u20AC1"));
        assertEquals("OBS\u00BF1", LingxingOmsClient.normalizeIdentity("OBS\u00BF1"));
        // 全角货币符单独归一真形，与真单 OBS1 不互撞
        assertEquals("OBS\u00A21", LingxingOmsClient.normalizeIdentity("OBS\uFFE01"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
        // 全角字母 B（U+FF22）为内容字符非分隔符：记号贴其前
        // 仍生成单个 '-'，不被吸收误撞 OBSB1
        assertEquals("OBS-B1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFF221"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u05B0\u00A98","customerCode":"AS\u05B0\u20ACD","currency":"USD",
           "receiver":{"name":"Avi\u00A9\u05B0Li","address":"9 \u2605Main St"},
           "items":[{"sku":"SKU\u05B0\uFFE1 1","qty":1,"productName":"gadget\u2192\u05B0x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u00A98", cmd.externalOrderNo(), "拉取层单号记号贴符号吸收");
        assertEquals("LINGXING:OBS\u00A98", cmd.businessIdentityKey());
        assertEquals("AS\u20ACD", cmd.storeCode(), "拉取层客户码记号贴符号吸收、符号保留");
        assertEquals("SKU\u00A3 1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 记号贴全角货币符吸收");
        assertEquals("Avi\u00A9\u05B0Li", cmd.recipientName(), "自由文本姓名保留符号/记号原样");
        assertEquals("9 \u2605Main St", cmd.recipientAddress());
        assertEquals("gadget\u2192\u05B0x", cmd.lines().get(0).declaredName());
    }
}
