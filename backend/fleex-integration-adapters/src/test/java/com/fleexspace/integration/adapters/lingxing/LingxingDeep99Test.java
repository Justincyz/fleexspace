// 文件说明：深挖九十九轮回归测试，验证 QA188 缺陷 D-188-01 修复——
// 不可见格式符（Cf/Cc/Co/Cn/U+FFFD/U+115F/U+2800 等）夹在组合
// 记号串与分隔符之间时吸收判定不透明、多生成一个 '-' 拆单；
// 裁定记号串相邻判定对全部 isInvisibleFormat 不可见符透明——
// 其本身维持移除口径、仅不打断吸收相邻性（同不可见记号
// U+FE0F/U+034F/U+180B 既有口径）。内容字符仍不纳入吸收、
// 真双分隔符保留不折叠、自由文本保留原样。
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

/**
* 深挖九十九轮：QA188 缺陷 D-188-01 修复。
* 不可见格式符夹在组合记号串与分隔符之间时吸收判定不透明、
* 多生成一个 '-'（OBS\u05B5<不可见>〈1→OBS-〈1、OBS〈<不可见>
* \u05B51→OBS〈-1、OBS\u05B5<不可见>-1→OBS--1 类形），与单
* 分隔符写法拆单；而不可见记号 U+FE0F/U+034F/U+180B 已透明
* 吸收，口径不一致。裁定（采 QA188 建议）：记号串相邻判定对
* 全部 isInvisibleFormat 不可见符透明——其本身维持移除口径、
* 仅不打断吸收相邻性；身份/币种两侧同口径，自由文本保留；
* 内容字符仍不纳入吸收、真双分隔符保留不折叠。
*/
class LingxingDeep99Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
    String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
        new BigDecimal(amount), currency);
    }

    @Test
    void invisibleBetweenMarkAndSeparatorAggregateAsOneOrder() {
        // QA188 探针：记号/不可见符/分隔符三序与单分隔符同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
        fee("OBS\u05B5\u200D\u30081", "1.00", "U\u05B5\u200D\u3008SD"),
        fee("OBS\u3008\u200D\u05B51", "1.00", "U\u3008\u200D\u05B5SD"),
        fee("OBS\u30081", "1.00", "U\u3008SD"),
        fee("OBS\u05B5\uFEFF-2", "1.00", "USD"),
        fee("OBS-\uFEFF\u05B52", "1.00", "USD"),
        fee("OBS-2", "1.00", "USD"),
        fee("OBS\u05B5\u0001\u20B43", "1.00", "USD"),
        fee("OBS\u20B4\u0001\u05B53", "1.00", "USD"),
        fee("OBS\u20B43", "1.00", "USD"),
        fee("OBS\u05B5\uFFFD_4", "1.00", "USD"),
        fee("OBS_\uFFFD\u05B54", "1.00", "USD"),
        fee("OBS_4", "1.00", "USD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
        "OBS\u30081", new LocalFee(new BigDecimal("3.00"), "U\u3008SD"),
        "OBS-2", new LocalFee(new BigDecimal("3.00"), "USD"),
        "OBS\u20B43", new LocalFee(new BigDecimal("3.00"), "USD"),
        "OBS_4", new LocalFee(new BigDecimal("3.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
        .reconcile(fees, no -> {
            lookedUp.add(no);
            return Optional.ofNullable(local.get(no));
        }, exceptions::add);
        assertEquals(4, result.ordersCompared(), "不可见符透明吸收后只对照四单");
        assertEquals(4, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(4, lookedUp.size(), "查口每单只收归一单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void invisibleFormatTransparentToAdjacency() {
        // QA188 探针全表：Cf/Cc/Co/Cn/替换符/填充符 + 已透明记号
        int[] invisibles = {
            // Cf 类（QA188 探针）
            0x200D, 0x200C, 0x200B, 0x2060, 0x00AD, 0x061C,
            0xE0020, 0xFEFF, 0x2064, 0x1BCA0, 0xE0001,
            // Cc/Co/Cn 与空白冒充/替换符（QA188 探针）
            0x0001, 0xE000, 0x0378, 0xFFFD, 0x115F, 0x2800,
            // 既有透明不可见记号（口径统一对照）
            0xFE0F, 0x034F, 0x180B};
        for (int cp : invisibles) {
            String invis = new String(Character.toChars(cp));
            String tag = "U+" + Integer.toHexString(cp);
            assertEquals("OBS\u30081",
            LingxingOmsClient.normalizeIdentity("OBS\u05B5" + invis + "\u30081"),
            "记号+不可见 " + tag + "+〈 吸收");
            assertEquals("OBS\u30081",
            LingxingOmsClient.normalizeIdentity("OBS\u3008" + invis + "\u05B51"),
            "〈+不可见 " + tag + "+记号 吸收");
            assertEquals("OBS-1",
            LingxingOmsClient.normalizeIdentity("OBS\u05B5" + invis + "-1"),
            "记号+不可见 " + tag + "+真连字符不生成双连字符");
            assertEquals("OBS-1",
            LingxingOmsClient.normalizeIdentity("OBS-" + invis + "\u05B51"),
            "真连字符+不可见 " + tag + "+记号 吸收");
            assertEquals("OBS\u20B41",
            LingxingOmsClient.normalizeIdentity("OBS\u05B5" + invis + "\u20B41"),
            "记号+不可见 " + tag + "+符号 ₴ 吸收");
        }
        // 多个不可见符叠加、记号串内夹不可见符同口径
        assertEquals("OBS\u30081", LingxingOmsClient.normalizeIdentity(
        "OBS\u05B5\u200D\uFEFF\u0001\u30081"));
        assertEquals("OBS\u30081", LingxingOmsClient.normalizeIdentity(
        "OBS\u05B5\u200D\u0652\u30081"));
        assertEquals("OBS\u30081", LingxingOmsClient.normalizeIdentity(
        "OBS\u3008\u200D\u05B5\uFEFF\u06521"));
        // 币种两侧对称
        assertEquals("U\u3008SD",
        LingxingFeeReconciliationService.normalizeCurrency("U\u05B5\u200D\u3008SD"));
        assertEquals("U\u3008SD",
        LingxingFeeReconciliationService.normalizeCurrency("U\u3008\uFEFF\u05B5SD"));
        assertEquals("U-SD",
        LingxingFeeReconciliationService.normalizeCurrency("U\u05B5\u0001-SD"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
        .reconcile(List.of(fee("OBS\u05B5\u200D\u30089", "5.00", "USD")),
        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS\u30089"));
        assertFalse(exceptions.get(0).contains("\u05B5"), "异常不含原组合记号");
        assertFalse(exceptions.get(0).contains("OBS-\u30089"), "异常不含多连字符形");
    }

    @Test
    void genuineSeparatorKeptAndNoCollision() {
        // 真双分隔符保留不折叠（透明判定不折叠真形）
        assertEquals("OBS--1", LingxingOmsClient.normalizeIdentity("OBS--1"));
        assertEquals("OBS\u3008\u30081",
        LingxingOmsClient.normalizeIdentity("OBS\u3008\u30081"));
        assertEquals("OBS-\u30081",
        LingxingOmsClient.normalizeIdentity("OBS-\u200D\u30081"));
        // 内容字符不纳入吸收：记号+不可见+™ 仍生成单个 '-' 不互撞
        assertEquals("OBS-TM1",
        LingxingOmsClient.normalizeIdentity("OBS\u05B5\u200D\u21221"));
        // 不可见符后为内容字符时记号仍生成单个 '-'，与真单不互撞
        assertEquals("OBS-1",
        LingxingOmsClient.normalizeIdentity("OBS\u05B5\u200D1"));
        assertEquals("OBS-1",
        LingxingOmsClient.normalizeIdentity("OBS\u200D\u05B51"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
        // 不可见符本身维持移除口径
        assertEquals("OBS\u30081",
        LingxingOmsClient.normalizeIdentity("OBS\u200D\u3008\uFEFF1"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
{"outboundOrderNo":"OBS\u05B5\u200D\u30088","customerCode":"AS\u3008\uFEFF\u05B5D","currency":"USD",
"receiver":{"name":"Avi\u200D\u05B5Li","address":"9 \uFEFFMain St"},
"items":[{"sku":"SKU\u05B5\u200D\u204E 1","qty":1,"productName":"gadget\u200D\u05B5x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u30088", cmd.externalOrderNo(), "拉取层单号不可见符透明吸收");
        assertEquals("LINGXING:OBS\u30088", cmd.businessIdentityKey());
        assertEquals("AS\u3008D", cmd.storeCode(), "拉取层客户码不可见符透明吸收、〈 保留");
        assertEquals("SKU\u204E 1", cmd.lines().get(0).externalSku(),
        "拉取层 SKU 记号+不可见+⁎ 吸收");
        assertEquals("Avi\u200D\u05B5Li", cmd.recipientName(), "自由文本姓名保留零宽/记号原样");
        assertEquals("gadget\u200D\u05B5x", cmd.lines().get(0).declaredName());
    }
}
