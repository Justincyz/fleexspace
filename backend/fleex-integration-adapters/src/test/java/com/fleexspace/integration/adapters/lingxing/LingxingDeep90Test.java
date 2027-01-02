// 文件说明：深挖九十轮回归测试，验证 QA179 缺陷 D-179-01 修复——
// 各文字系统组合记号作分隔符在对照层与拉取层身份字段/币种
// 两侧归一 '-'，不被移除与真单互撞、不拆单误报；不可见格式符
// （变体选择符/标签符/词连接符/组合连接符）维持移除口径，
// 真引号与自由文本保留原样，边缘组合记号维持填充去除。
// 来源：qa/reports/QA核验报告-第179轮-深挖八十九轮黑盒.md。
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
 * 深挖九十轮：QA179 缺陷 D-179-01 修复。
 * 各文字系统组合记号作分隔符被不可见格式口径（Mn/Me/Mc 类）
 * 移除（OBS+符号+1→OBS1，与真单互撞）：希伯来重音
 * U+0591–05BD、阿拉伯元音符 U+064B–065F+U+0670、泰文记号
 * U+0E31–0E3A、乐谱组合符 U+1D165–1D172、高棉固有元音
 * U+17B4–17B5、西里尔/天城文扩展组合符 U+2CEF–2CF1/
 * U+A8E0–A8F1、古彼尔姆组合字母 U+10376–1037A、U+FB1E
 * 全段探针均 removed。
 * 裁定口径：身份字段/币种两侧上述各段全段在 NFKC/移除前逐个
 * 归一单个 '-'（含段内未分配保留码点，同 D-178-01 块内口径）；
 * 并立通则——其余文字系统组合记号（Mn/Me/Mc 类）作身份字段
 * 内部（非边缘）字符一律归一 '-'，不再逐文字系统枚举；
 * 不可见格式符维持移除口径：U+034F 组合连接符、变体选择符
 * U+FE00–FE0F/U+E0100–E01EF、蒙古自由变体选择符
 * U+180B–180D、标签符 U+E0020–E007F、词连接符
 * U+2060–2064（D-162-01/D-164-01 不可见填充，非可见分隔符）；
 * 边缘组合记号维持填充去除（D-164-01）；真引号 '/" 与反引号
 * ` 为合法单号字符保留原样；自由文本保留原样。
 */
class LingxingDeep90Test {

    /** 各文字系统组合记号变体后均归一为 OBS-1 的写法
     *  （QA179 探针各类 + 通则例 U+093E/U+A670），共 18 类。 */
    private static final String[] OBS1_VARIANTS = {
            "OBS\u05911", // Hebrew accent etnahta
            "OBS\u05BD1", // Hebrew point meteg
            "OBS\u064B1", // Arabic fathatan
            "OBS\u065F1", // Arabic wavy hamza below
            "OBS\u06701", // Arabic letter superscript alef
            "OBS\u0E311", // Thai mai han-akat
            "OBS\u0E3A1", // Thai phinthu
            "OBS\uD834\uDD651", // U+1D165 musical combining stem
            "OBS\uD834\uDD721", // U+1D172 musical combining end phrase
            "OBS\u17B41", // Khmer vowel inherent aq
            "OBS\u17B51", // Khmer vowel inherent aa
            "OBS\u2CEF1", // Coptic combining ni above
            "OBS\uA8E01", // combining Devanagari digit zero
            "OBS\uD800\uDF761", // U+10376 combining Old Permic letter an
            "OBS\uFB1E1", // Hebrew point Judeo-Spanish varika
            "OBS\u093E1", // Devanagari vowel sign aa（Mc 通则例）
            "OBS\uA6701", // combining Cyrillic ten millions（Me 通则例）
            "OBS\u0EB11"}; // Lao vowel sign mai kan（Mc 通则例）

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void scriptCombiningMarkVariantsAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("18.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "组合记号变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void scriptCombiningMarkFamilyNormalizes() {
        // QA179 探针各段全段逐个归一 '-'（含段内未分配保留码点）：
        // 0591–05BD 45 + 064B–065F 21 + 0670 1 + 0E31–0E3A 10
        // + 1D165–1D172 14 + 17B4–17B5 2 + 2CEF–2CF1 3
        // + A8E0–A8F1 18 + 10376–1037A 5 + FB1E 1 = 120
        int[][] ranges = {{0x0591, 0x05BD}, {0x064B, 0x065F},
                {0x0670, 0x0670}, {0x0E31, 0x0E3A},
                {0x1D165, 0x1D172}, {0x17B4, 0x17B5},
                {0x2CEF, 0x2CF1}, {0xA8E0, 0xA8F1},
                {0x10376, 0x1037A}, {0xFB1E, 0xFB1E}};
        StringBuilder all = new StringBuilder("OBS");
        for (int[] range : ranges) {
            for (int cp = range[0]; cp <= range[1]; cp++) {
                all.appendCodePoint(cp);
            }
        }
        all.append('1');
        // 深挖九十二轮 D-181-01：整段连写为一记号串，只生成
        // 单个 '-'（逐个内部归一见 Deep92 全段断言）
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity(all.toString()));
    }

    @Test
    void combiningMarksNormalizeBeforeRemovalInvisibleKeptRemoved() {
        // 原被移除与真单互撞：不得归一为 OBS1
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u05911"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u064B1"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\uD834\uDD651"));
        // 通则：未枚举文字系统组合记号内部同口径归一 '-'
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u093E1"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\uA6701"));
        // 不可见格式符维持 D-162-01/D-164-01 移除口径（裁定）：
        // 变体选择符/增补变体选择符/蒙古自由变体选择符/
        // 标签符/词连接符/组合连接符均非可见分隔符
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS\uFE0F1"));
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity(
                        "OBS\uDB40\uDD001")); // U+E0100
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS\u180B1"));
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity(
                        "OBS\uDB40\uDC201")); // U+E0020 标签空格
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS\u20601"));
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS\u034F1"));
        // 边缘组合记号维持填充去除（D-164-01），不生成连字符
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("\u093EOBS-1\uA670"));
        // 真单 OBS1 本身为合法单号，保留原样与变体形不互撞
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS1"));
        // 币种两侧同口径：组合记号币种归一
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\u0591D"));
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\u093ED"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS\u064B4",
                 "customerCode":"AS\u0E31D",
                 "currency":"USD",
                 "receiver":{"name":"Avi\u0591 Li\u17B4 Na",
                             "address":"123 \uFB1EMain\u093E St"},
                 "items":[{"sku":"SKU\uA8E01","qty":1,
                           "productName":"gadget\u2CEF \u0670x\u0E3Ay"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号阿拉伯元音符归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(),
                "拉取层客户码泰文记号归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 天城文组合符归一单个连字符");
        assertEquals("Avi\u0591 Li\u17B4 Na", cmd.recipientName(),
                "自由文本姓名保留组合记号原样");
        assertEquals("123 \uFB1EMain\u093E St", cmd.recipientAddress(),
                "自由文本地址保留希伯来记号/天城文元音符原样");
        assertEquals("gadget\u2CEF \u0670x\u0E3Ay",
                cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做组合记号映射");
    }

    @Test
    void genuineQuotesNotDestroyed() {
        // 真引号 '/" 与反引号 ` 为合法单号字符，保留原样
        // （组合记号变体已归一，不与真形混淆）。
        assertEquals("OBS'1",
                LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",
                LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",
                LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
