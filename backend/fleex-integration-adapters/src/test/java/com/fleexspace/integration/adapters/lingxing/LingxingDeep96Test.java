// 文件说明：深挖九十六轮回归测试，验证 QA185 缺陷 D-185-01 修复——
// 其余符号族（¤¬、货币符 ₹₽₩₿₺、数学符 ∑√∞≈≠≤≥、装饰符
// ☆✔✗♥♠♣♦♪、箭头 ←↑↓↔⇒、‱‸※℮ 与全角 ￢￦）单独作分隔符
// 保留原样，但组合记号贴其前后时吸收判定未覆盖、多生成一个 '-'
// 拆单；裁定其余符号族纳入分隔符族吸收口径、本身保留真形
// （全角 ￢￦ 经 NFKC 归一 ¬₩），同深挖九十五轮符号族裁定。
// 全角断线 ￤ U+FFE4 单独归一 '-' 但记号贴其前后生成双连字符、
// 间距克隆符 ¨¯´¸￣ 单独分解为空格但记号贴其前后生成空格形，
// 一并同口径：归一单个 '-'、记号整串吸收不生成双连字符/空格形。
// ªºµ²³¹ 与 ™№ 等 NFKC 分解为字母数字者为内容字符不纳入吸收。
// 自由文本保留原样。
// 来源：qa/reports/QA核验报告-第185轮-深挖九十五轮黑盒.md。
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
 * 深挖九十六轮：QA185 缺陷 D-185-01 修复。
 * 其余符号族 ¤ U+00A4/¬ U+00AC、货币符 ₹ U+20B9/₽ U+20BD/
 * ₩ U+20A9/₿ U+20BF/₺ U+20BA、数学符 ∑ U+2211/√ U+221A/
 * ∞ U+221E/≈ U+2248/≠ U+2260/≤ U+2264/≥ U+2265、装饰符
 * ☆ U+2606/✔ U+2714/✗ U+2717/♥ U+2665/♠ U+2660/♣ U+2663/
 * ♦ U+2666/♪ U+266A、箭头 ← U+2190/↑ U+2191/↓ U+2193/
 * ↔ U+2194/⇒ U+21D2、‱ U+2031/‸ U+2038/※ U+203B/
 * ℮ U+212E 与全角 ￢ U+FFE2/￦ U+FFE6 单独作分隔符保留原样
 * （全角经 NFKC 归一 ¬₩），但组合记号贴其前后时吸收判定
 * 未覆盖、多生成一个 '-'（OBS\u05B0¤1→OBS-¤1、
 * OBS¤\u05B01→OBS¤-1），与单分隔符写法拆单；★✓→ 已吸收
 * 而 ☆✔✗ 与其余箭头未吸收、€£¥¢ 已吸收而其余货币符未吸收，
 * 口径不一致。另全角断线 ￤ U+FFE4 单独归一 '-'（OBS￤1→
 * OBS-1）但记号贴其前后生成双连字符 OBS--1；间距克隆符
 * ¨ U+00A8/¯ U+00AF/´ U+00B4/¸ U+00B8/￣ U+FFE3 单独分解
 * 为空格（OBS 1）但记号贴其前后生成 OBS- 1/OBS -1。
 * 裁定：其余符号族纳入分隔符族吸收口径、本身保留真形——
 * 记号贴其前后整串吸收不另生成 '-'；全角断线/间距克隆符
 * 同口径归一单个 '-'、记号吸收不生成双连字符/空格形；
 * ªºµ²³¹ 与 ™№ 等 NFKC 分解为字母数字者为内容字符不纳入，
 * 记号贴其前仍生成单个 '-' 不互撞；真双符号保留不折叠；
 * 自由文本保留原样。
 */
class LingxingDeep96Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void markAdjacentSymbolsAggregateAsOneOrder() {
        // QA185 探针：记号贴 ¤/₹/☆/← 两序与单分隔符同单聚合；
        // 全角断线/间距克隆符记号两序与单分隔符同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
                fee("OBS\u05B0\u00A41", "1.00", "U\u05B0\u00A4SD"),
                fee("OBS\u00A4\u05B01", "1.00", "U\u00A4\u05B0SD"),
                fee("OBS\u00A41", "1.00", "U\u00A4SD"),
                fee("OBS\u05B0\u20B92", "1.00", "USD"),
                fee("OBS\u20B9\u05B02", "1.00", "USD"),
                fee("OBS\u20B92", "1.00", "USD"),
                fee("OBS\u05B0\u26063", "1.00", "USD"),
                fee("OBS\u2606\u05B03", "1.00", "USD"),
                fee("OBS\u26063", "1.00", "USD"),
                fee("OBS\u05B0\u21904", "1.00", "USD"),
                fee("OBS\u2190\u05B04", "1.00", "USD"),
                fee("OBS\u21904", "1.00", "USD"),
                fee("OBS\u05B0\uFFE45", "1.00", "USD"),
                fee("OBS\uFFE4\u05B05", "1.00", "USD"),
                fee("OBS\uFFE45", "1.00", "USD"),
                fee("OBS\u05B0\u00A86", "1.00", "USD"),
                fee("OBS\u00A8\u05B06", "1.00", "USD"),
                fee("OBS\u00A86", "1.00", "USD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS\u00A41", new LocalFee(new BigDecimal("3.00"), "U\u00A4SD"),
                "OBS\u20B92", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS\u26063", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS\u21904", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS-5", new LocalFee(new BigDecimal("3.00"), "USD"),
                "OBS-6", new LocalFee(new BigDecimal("3.00"), "USD"));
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
    void markAbsorbedBySymbolFamily() {
        // 其余符号族全表两序吸收、双记号串同口径，币种两侧对称
        int[] symbols = {0x00A4, 0x00AC, 0x20B9, 0x20BD, 0x20A9, 0x20BF,
                0x20BA, 0x2211, 0x221A, 0x221E, 0x2248, 0x2260, 0x2264,
                0x2265, 0x2606, 0x2714, 0x2717, 0x2665, 0x2660, 0x2663,
                0x2666, 0x266A, 0x2190, 0x2191, 0x2193, 0x2194, 0x21D2,
                0x2031, 0x2038, 0x203B, 0x212E};
        for (int cp : symbols) {
            String sym = new String(Character.toChars(cp));
            assertEquals("OBS" + sym + "1",
                    LingxingOmsClient.normalizeIdentity("OBS\u05B0" + sym + "1"),
                    "记号贴符号 U+" + Integer.toHexString(cp) + " 前吸收");
            assertEquals("OBS" + sym + "1",
                    LingxingOmsClient.normalizeIdentity("OBS" + sym + "\u05B01"),
                    "记号贴符号 U+" + Integer.toHexString(cp) + " 后吸收");
        }
        // 全角 ￢￦ 经 NFKC 归一 ¬₩、吸收判定同覆盖
        int[] fullwidth = {0xFFE2, 0xFFE6};
        String genuine = "\u00AC\u20A9";
        for (int i = 0; i < fullwidth.length; i++) {
            String fw = new String(Character.toChars(fullwidth[i]));
            assertEquals("OBS" + genuine.charAt(i) + "1",
                    LingxingOmsClient.normalizeIdentity("OBS\u05B0" + fw + "1"),
                    "记号贴全角符号 U+" + Integer.toHexString(fullwidth[i]) + " 前吸收");
            assertEquals("OBS" + genuine.charAt(i) + "1",
                    LingxingOmsClient.normalizeIdentity("OBS" + fw + "\u05B01"),
                    "记号贴全角符号 U+" + Integer.toHexString(fullwidth[i]) + " 后吸收");
        }
        // 全角断线/间距克隆符归一单个 '-'、记号两序吸收
        int[] dashLike = {0xFFE4, 0x00A8, 0x00AF, 0x00B4, 0x00B8, 0xFFE3};
        for (int cp : dashLike) {
            String sym = new String(Character.toChars(cp));
            assertEquals("OBS-1",
                    LingxingOmsClient.normalizeIdentity("OBS" + sym + "1"),
                    "U+" + Integer.toHexString(cp) + " 单独归一单个 '-'");
            assertEquals("OBS-1",
                    LingxingOmsClient.normalizeIdentity("OBS\u05B0" + sym + "1"),
                    "记号贴 U+" + Integer.toHexString(cp) + " 前吸收不生成双连字符/空格形");
            assertEquals("OBS-1",
                    LingxingOmsClient.normalizeIdentity("OBS" + sym + "\u05B01"),
                    "记号贴 U+" + Integer.toHexString(cp) + " 后吸收不生成双连字符/空格形");
        }
        assertEquals("OBS\u00A41",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0\u0652\u00A41"));
        // 币种侧其余符号族同口径
        assertEquals("U\u20B9SD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\u20B9SD"));
        assertEquals("U\u20B9SD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u20B9\u05B0SD"));
        assertEquals("U\u20A9SD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\uFFE6SD"));
        assertEquals("U-SD",
                LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\u00A8SD"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B0\u00A49", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS\u00A49"));
        assertFalse(exceptions.get(0).contains("\u05B0"), "异常不含原组合记号");
        assertFalse(exceptions.get(0).contains("OBS-\u00A49"), "异常不含多连字符形");
    }

    @Test
    void genuineSymbolsKeptAndNoCollision() {
        // 真符号保留原样，真双符号不折叠
        assertEquals("OBS\u00A41", LingxingOmsClient.normalizeIdentity("OBS\u00A41"));
        assertEquals("OBS\u00A4\u00A41",
                LingxingOmsClient.normalizeIdentity("OBS\u00A4\u00A41"));
        assertEquals("OBS\u20B91", LingxingOmsClient.normalizeIdentity("OBS\u20B91"));
        assertEquals("OBS\u21901", LingxingOmsClient.normalizeIdentity("OBS\u21901"));
        // 全角 ￢ 单独归一真形，与真单 OBS1 不互撞
        assertEquals("OBS\u00AC1", LingxingOmsClient.normalizeIdentity("OBS\uFFE21"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
        // ªºµ²³¹ 与 ™№ NFKC 分解为字母数字、为内容字符不纳入
        // 吸收：记号贴其前仍生成单个 '-'，不被吸收误撞
        assertEquals("OBS-a1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u00AA1"));
        assertEquals("OBS-o1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u00BA1"));
        assertEquals("OBS-u1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u00B51"));
        assertEquals("OBS-21", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u00B21"));
        assertEquals("OBS-31", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u00B31"));
        assertEquals("OBS-11", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u00B91"));
        assertEquals("OBS-TM1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u21221"));
        assertEquals("OBS-No1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u21161"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u05B0\u00A48","customerCode":"AS\u05B0\u20B9D","currency":"USD",
           "receiver":{"name":"Avi\u00A4\u05B0Li","address":"9 \u2606Main St"},
           "items":[{"sku":"SKU\u05B0\uFFE6 1","qty":1,"productName":"gadget\u2190\u05B0x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u00A48", cmd.externalOrderNo(), "拉取层单号记号贴符号吸收");
        assertEquals("LINGXING:OBS\u00A48", cmd.businessIdentityKey());
        assertEquals("AS\u20B9D", cmd.storeCode(), "拉取层客户码记号贴符号吸收、符号保留");
        assertEquals("SKU\u20A9 1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 记号贴全角货币符吸收");
        assertEquals("Avi\u00A4\u05B0Li", cmd.recipientName(), "自由文本姓名保留符号/记号原样");
        assertEquals("9 \u2606Main St", cmd.recipientAddress());
        assertEquals("gadget\u2190\u05B0x", cmd.lines().get(0).declaredName());
    }
}
