// 文件说明：深挖九十八轮回归测试，验证 QA187 缺陷 D-187-01 修复——
// CJK 括号 〈〉《》【】〔〕〖〗〘〙〚〛、Po ⁎⁑⁂⁓、Pc ⁀⁔‿
// 单独作分隔符保留原样，但组合记号贴其前后时吸收判定未覆盖、
// 多生成一个 '-' 拆单；裁定按 Unicode 通用类别 P 类标点族通则
// （Pc 连接/Pd 破折/Ps 开括号/Pe 闭括号/Pi 始引号/Pf 终引号/
// Po 其余标点）纳入吸收口径、本身保留真形，免逐族枚举。
// NFKC 分解含 ASCII 字母数字者为内容字符不纳入吸收；不可见符
// （U+FFFD 等）维持移除口径不吸收，免与真单互撞。自由文本保留原样。
// 来源：qa/reports/QA核验报告-第187轮-深挖九十七轮黑盒.md。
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
* 深挖九十八轮：QA187 缺陷 D-187-01 修复。
* CJK 括号与部分标点单独作分隔符保留原样，但组合记号贴其
* 前后时吸收判定未覆盖、多生成一个 '-'（OBS\u05B0〈1→
* OBS-〈1、OBS〈\u05B01→OBS〈-1 类形），与单分隔符写法拆单；
* 「」『』 等直角引号已吸收而其余 CJK 括号未吸收、真双标点/
* 双符号已纳入吸收口径而 ⁎⁑⁂⁓⁀⁔‿ 未吸收，口径不一致。
* 裁定：按 Unicode 通用类别 P 类标点族通则（Pc/Pd/Ps/Pe/Pi/
* Pf/Po）纳入分隔符族吸收口径、本身保留真形——记号贴其前后
* 整串吸收不另生成 '-'，免逐族枚举；真双标点保留不折叠；
* NFKC 分解含 ASCII 字母数字者为内容字符不纳入（同 D-186-01
* S 类通则例外）；不可见符 U+FFFD 维持移除口径不吸收；
* 自由文本保留原样。
*/
class LingxingDeep98Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
    String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
        new BigDecimal(amount), currency);
    }

    @Test
    void markAdjacentPunctuationAggregateAsOneOrder() {
        // QA187 探针：记号贴 〈/【/⁎/⁀ 两序与单分隔符同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
        fee("OBS\u05B0\u30081", "1.00", "U\u05B0\u3008SD"),
        fee("OBS\u3008\u05B01", "1.00", "U\u3008\u05B0SD"),
        fee("OBS\u30081", "1.00", "U\u3008SD"),
        fee("OBS\u05B0\u30102", "1.00", "USD"),
        fee("OBS\u3010\u05B02", "1.00", "USD"),
        fee("OBS\u30102", "1.00", "USD"),
        fee("OBS\u05B0\u204E3", "1.00", "USD"),
        fee("OBS\u204E\u05B03", "1.00", "USD"),
        fee("OBS\u204E3", "1.00", "USD"),
        fee("OBS\u05B0\u20404", "1.00", "USD"),
        fee("OBS\u2040\u05B04", "1.00", "USD"),
        fee("OBS\u20404", "1.00", "USD"),
        fee("OBS\u05B0\u301B5", "1.00", "USD"),
        fee("OBS\u301B\u05B05", "1.00", "USD"),
        fee("OBS\u301B5", "1.00", "USD"),
        fee("OBS\u05B0\u203F6", "1.00", "USD"),
        fee("OBS\u203F\u05B06", "1.00", "USD"),
        fee("OBS\u203F6", "1.00", "USD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
        "OBS\u30081", new LocalFee(new BigDecimal("3.00"), "U\u3008SD"),
        "OBS\u30102", new LocalFee(new BigDecimal("3.00"), "USD"),
        "OBS\u204E3", new LocalFee(new BigDecimal("3.00"), "USD"),
        "OBS\u20404", new LocalFee(new BigDecimal("3.00"), "USD"),
        "OBS\u301B5", new LocalFee(new BigDecimal("3.00"), "USD"),
        "OBS\u203F6", new LocalFee(new BigDecimal("3.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
        .reconcile(fees, no -> {
            lookedUp.add(no);
            return Optional.ofNullable(local.get(no));
        }, exceptions::add);
        assertEquals(6, result.ordersCompared(), "标点贴记号吸收后只对照六单");
        assertEquals(6, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(6, lookedUp.size(), "查口每单只收归一单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void markAbsorbedByPunctuationCategoryRule() {
        // QA187 探针全表两序吸收（P 类通则）+ 七小类代表
        int[] punctuation = {
            // Ps/Pe CJK 括号（QA187 探针）
            0x3008, 0x3009, 0x300A, 0x300B, 0x3010, 0x3011,
            0x3014, 0x3015, 0x3016, 0x3017, 0x3018, 0x3019,
            0x301A, 0x301B,
            // Po（QA187 探针）
            0x204E, 0x2051, 0x2042, 0x2053,
            // Pc（QA187 探针）
            0x2040, 0x2054, 0x203F,
            // Ps/Pe 其余代表：白括号、半括号、装饰括号
            0x2985, 0x2986, 0x2997, 0x2998, 0x29D8, 0x29D9,
            0x2E22, 0x2E23, 0x2E24, 0x2E25, 0x2E26, 0x2E27,
            0x2E28, 0x2E29, 0xFD3E, 0xFD3F,
            // Pi/Pf 代表：替代/点/表意/转写括号
            0x2E02, 0x2E03, 0x2E04, 0x2E05, 0x2E09, 0x2E0A,
            0x2E0C, 0x2E0D, 0x2E1C, 0x2E1D,
            // Pd 代表：亚美尼亚/蒙古连字符、数字破折、双斜线连字符
            0x1806, 0x2E17, 0x2E1A, 0x2E40,
            // Po 其余代表：各文字系统句读与编辑标点
            0x2050, 0x055A, 0x05C3, 0x0609, 0x061E, 0x0700,
            0x0964, 0x104A, 0x1362, 0x17D4, 0x1803,
            0x2E2E, 0x2E30, 0x2E32, 0x2E33,
            0x2E34, 0x2E35, 0x2E36, 0x2E38, 0x2E39,
            0x2E41};
        for (int cp: punctuation) {
            String punct = new String(Character.toChars(cp));
            assertEquals("OBS" + punct + "1",
            LingxingOmsClient.normalizeIdentity("OBS\u05B0" + punct + "1"),
            "记号贴标点 U+" + Integer.toHexString(cp) + " 前吸收");
            assertEquals("OBS" + punct + "1",
            LingxingOmsClient.normalizeIdentity("OBS" + punct + "\u05B01"),
            "记号贴标点 U+" + Integer.toHexString(cp) + " 后吸收");
        }
        // 本就归一 '-' 的 Pd/Po（亚美尼亚连字符/数字破折/词分隔中点/
        // 两em破折）记号贴其前后只生成单个 '-'，不生成双连字符
        for (int cp : new int[]{0x058A, 0x2012, 0x2E31, 0x2E3B}) {
            String punct = new String(Character.toChars(cp));
            assertEquals("OBS-1",
            LingxingOmsClient.normalizeIdentity("OBS\u05B0" + punct + "1"));
            assertEquals("OBS-1",
            LingxingOmsClient.normalizeIdentity("OBS" + punct + "\u05B01"));
        }
        // 双记号串同口径，币种两侧对称
        assertEquals("OBS\u30081",
        LingxingOmsClient.normalizeIdentity("OBS\u05B0\u0652\u30081"));
        assertEquals("U\u3008SD",
        LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\u3008SD"));
        assertEquals("U\u3008SD",
        LingxingFeeReconciliationService.normalizeCurrency("U\u3008\u05B0SD"));
        assertEquals("U\u2040SD",
        LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\u2040SD"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
        .reconcile(List.of(fee("OBS\u05B0\u30089", "5.00", "USD")),
        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS\u30089"));
        assertFalse(exceptions.get(0).contains("\u05B0"), "异常不含原组合记号");
        assertFalse(exceptions.get(0).contains("OBS-\u30089"), "异常不含多连字符形");
    }

    @Test
    void genuinePunctuationKeptAndNoCollision() {
        // 真标点保留原样，真双标点不折叠
        assertEquals("OBS\u30081", LingxingOmsClient.normalizeIdentity("OBS\u30081"));
        assertEquals("OBS\u3008\u30081",
        LingxingOmsClient.normalizeIdentity("OBS\u3008\u30081"));
        assertEquals("OBS\u20401", LingxingOmsClient.normalizeIdentity("OBS\u20401"));
        assertEquals("OBS\u204E\u204E1",
        LingxingOmsClient.normalizeIdentity("OBS\u204E\u204E1"));
        // 内容字符（NFKC 分解含 ASCII 字母数字）不纳入吸收：
        // 记号贴其前仍生成单个 '-'，不被吸收误撞（同 D-186-01）
        assertEquals("OBS-TM1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u21221"));
        assertEquals("OBS-A1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u24B61"));
        // 不可见符 U+FFFD 维持移除口径不吸收，与真单 OBS1 不互撞
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFFFD1"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\uFFFD\u05B01"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
{"outboundOrderNo":"OBS\u05B0\u30088","customerCode":"AS\u05B0\u2040D","currency":"USD",
"receiver":{"name":"Avi\u3008\u05B0Li","address":"9 \u3010Main St"},
"items":[{"sku":"SKU\u05B0\u204E 1","qty":1,"productName":"gadget\u203F\u05B0x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u30088", cmd.externalOrderNo(), "拉取层单号记号贴标点吸收");
        assertEquals("LINGXING:OBS\u30088", cmd.businessIdentityKey());
        assertEquals("AS\u2040D", cmd.storeCode(), "拉取层客户码记号贴标点吸收、标点保留");
        assertEquals("SKU\u204E 1", cmd.lines().get(0).externalSku(),
        "拉取层 SKU 记号贴 ⁎ 吸收");
        assertEquals("Avi\u3008\u05B0Li", cmd.recipientName(), "自由文本姓名保留标点/记号原样");
        assertEquals("9 \u3010Main St", cmd.recipientAddress());
        assertEquals("gadget\u203F\u05B0x", cmd.lines().get(0).declaredName());
    }
}
