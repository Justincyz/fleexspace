// 文件说明：深挖八十九轮回归测试，验证 QA178 缺陷 D-178-01 修复——
// 组合附加符号扩展块等作分隔符在对照层与拉取层身份字段/币种
// 两侧归一 '-'，不被移除与真单互撞、不拆单误报；真引号与
// 自由文本保留原样，块外孤立未分配码点维持移除口径。
// 来源：qa/reports/QA核验报告-第178轮-深挖八十八轮黑盒.md。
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
 * 深挖八十九轮：QA178 缺陷 D-178-01 修复。
 * 组合附加符号扩展块作分隔符被不可见格式口径（Mn/Me/Cn 类）
 * 移除（OBS+符号+1→OBS1，与真单互撞）：补充块 U+1AB0–1AFF、
 * 扩展块 U+1DC0–1DFF、半组合符 U+FE20–FE2F、符号组合符
 * U+20D0–20FF、西里尔组合符 U+0483–0489 全段探针均 removed；
 * 卢恩标点 ᛬᛭（U+16EC/16ED，᛫ 已于八十八轮归一）、修饰
 * 声调字母 ꜀–ꜟ（U+A700–A71F）作分隔符未归一 '-'。
 * 裁定口径：身份字段/币种两侧上述各块全段在 NFKC/移除前逐个
 * 归一单个 '-'，含块内未分配保留码点（U+1ACF–1AFF、
 * U+20F1–20FF，块为组合记号预留、未来分配亦为组合记号，
 * 先行归一防互撞）；块外孤立未分配码点（如 U+0378）无组合
 * 语义，维持 D-164-01 不可见移除口径；U+034F 组合连接符
 * 维持移除（D-162-01）；真引号 '/" 与反引号 ` 为合法单号
 * 字符保留原样；自由文本保留原样。
 */
class LingxingDeep89Test {

    /** 扩展块变体后均归一为 OBS-1 的写法（QA178 探针各类，
     *  含块内未分配保留码点），共 17 类。 */
    private static final String[] OBS1_VARIANTS = {
            "OBS\u1AB01", // combining doubled circumflex accent
            "OBS\u1ACE1", // combining asterisk above（补充块末分配）
            "OBS\u1ACF1", // 补充块未分配保留码点
            "OBS\u1DC01", // combining dotted grave accent
            "OBS\u1DFF1", // combining right arrowhead and down arrowhead below
            "OBS\uFE201", // combining ligature left half
            "OBS\uFE2F1", // combining Cyrillic titlo right half
            "OBS\u20D01", // combining left harpoon above
            "OBS\u20F01", // combining asterisk above（符号块末分配）
            "OBS\u20FF1", // 符号块未分配保留码点
            "OBS\u04831", // combining Cyrillic titlo
            "OBS\u04881", // combining Cyrillic millions sign（Me 围合）
            "OBS\u04891", // combining Cyrillic billions sign（Me 围合）
            "OBS\u16EC1", // runic multiple punctuation ᛬
            "OBS\u16ED1", // runic cross punctuation ᛭
            "OBS\uA7001", // modifier letter Chinese tone yin ping ꜀
            "OBS\uA71F1"}; // modifier letter low inverted exclamation mark ꜟ

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void combiningExtensionVariantsAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("17.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "扩展块变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void combiningExtensionFamilyNormalizes() {
        // 各块全段逐个归一 '-'（含块内未分配保留码点）：
        // 1AB0–1AFF 80 + 1DC0–1DFF 64 + FE20–FE2F 16
        // + 20D0–20FF 48 + 0483–0489 7 + 16EC–16ED 2
        // + A700–A71F 32 = 249
        int[][] ranges = {{0x1AB0, 0x1AFF}, {0x1DC0, 0x1DFF},
                {0xFE20, 0xFE2F}, {0x20D0, 0x20FF},
                {0x0483, 0x0489}, {0x16EC, 0x16ED},
                {0xA700, 0xA71F}};
        StringBuilder all = new StringBuilder("OBS");
        for (int[] range : ranges) {
            for (int cp = range[0]; cp <= range[1]; cp++) {
                all.appendCodePoint(cp);
            }
        }
        all.append('1');
        // 深挖九十二轮 D-181-01：记号串贴可见分隔符吸收，
        // 只剩可见分隔符 16EC–16ED 2 + A700–A71F 32 = 34 个 '-'
        assertEquals("OBS" + "-".repeat(34) + "1",
                LingxingOmsClient.normalizeIdentity(all.toString()));
    }

    @Test
    void combiningExtensionsNormalizeBeforeRemoval() {
        // 原被移除与真单互撞：不得归一为 OBS1
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u1AB01"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u20D01"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u04881"));
        // 块内未分配保留码点同口径归一 '-'
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u1ACF1"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u20FF1"));
        // 块外孤立未分配码点维持 D-164-01 移除口径
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS\u03781"));
        // U+034F 组合连接符不可见填充口径不变（D-162-01）
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS\u034F1"));
        // 真单 OBS1 本身为合法单号，保留原样与变体形不互撞
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS1"));
        // 币种两侧同口径：扩展块/声调字母币种归一
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\u1DC0D"));
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\uA700D"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS\u1DC04",
                 "customerCode":"AS\u16ECD",
                 "currency":"USD",
                 "receiver":{"name":"Cafe\u1DC0 Li\uFE20 Na",
                             "address":"123 \uA700Main\u0483 St"},
                 "items":[{"sku":"SKU\u20D01","qty":1,
                           "productName":"gadget\u1AB0 \u16EDx\uA71F"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号扩展块组合符归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(),
                "拉取层客户码卢恩标点归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 符号组合符归一单个连字符");
        assertEquals("Cafe\u1DC0 Li\uFE20 Na", cmd.recipientName(),
                "自由文本姓名保留组合符原样");
        assertEquals("123 \uA700Main\u0483 St", cmd.recipientAddress(),
                "自由文本地址保留声调字母/西里尔组合符原样");
        assertEquals("gadget\u1AB0 \u16EDx\uA71F",
                cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做扩展块映射");
    }

    @Test
    void genuineQuotesNotDestroyed() {
        // 真引号 '/" 与反引号 ` 为合法单号字符，保留原样
        // （扩展块变体已归一，不与真形混淆）。
        assertEquals("OBS'1",
                LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",
                LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",
                LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
