// 文件说明：深挖八十七轮回归测试，验证 QA176 缺陷 D-176-01 修复——
// 其余修饰字母（上标字母/声调条/箭头头等）作分隔符在对照层与
// 拉取层身份字段/币种两侧归一 '-'，不拆单误报；真引号与自由
// 文本保留原样。
// 来源：qa/reports/QA核验报告-第176轮-深挖八十六轮黑盒.md。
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
 * 深挖八十七轮：QA176 缺陷 D-176-01 修复。
 * 其余修饰字母作分隔符未归一 '-'——
 * ʰʱʲʳʴʵʶʷʸ（U+02B0–02B8）、˞˟（U+02DE–02DF）、
 * ˠˡˢˣˤ˥˦˧˨˩˪˫（U+02E0–02EB）、ˬ˭ˮ˯˰˱˲˳（U+02EC–02F3）、
 * ˵˶˷˸˹˺˻˼˽˾˿（U+02F5–02FF；U+02F4 已于八十五轮归一）。
 * 其中 ʰʱʲʳʴʵʶʷʸˠˡˢˣˤ NFKC 分解为普通字母
 * （h/ɦ/j/r/ɹ/ɻ/ʁ/w/y/ɣ/l/s/x/ʕ），查口收到 OBSh1 类
 * 字母形拆单误报（拼音/音标复制粘贴为真实场景）。
 * 裁定口径：身份字段/币种两侧修饰字母族归一 '-'；NFKC 分解
 * 为字母者须在 NFKC 前归一单个 '-'，不生成字母形；真引号
 * '/" 与反引号 ` 为合法单号字符保留原样不误伤；自由文本
 * 保留原样。至此 Spacing Modifier Letters 块（U+02B0–02FF）
 * 全覆盖。
 */
class LingxingDeep87Test {

    /** 修饰字母变体后均归一为 OBS-1 的写法（QA176 探针各类），
     *  共 42 类。 */
    private static final String[] OBS1_VARIANTS = {
            "OBS\u02B01", // modifier letter small h
            "OBS\u02B11", // modifier letter small h with hook
            "OBS\u02B21", // modifier letter small j
            "OBS\u02B31", // modifier letter small r
            "OBS\u02B41", // modifier letter small turned r
            "OBS\u02B51", // modifier letter small turned r with hook
            "OBS\u02B61", // modifier letter small capital inverted r
            "OBS\u02B71", // modifier letter small w
            "OBS\u02B81", // modifier letter small y
            "OBS\u02DE1", // modifier letter rhotic hook
            "OBS\u02DF1", // modifier letter cross accent
            "OBS\u02E01", // modifier letter small gamma
            "OBS\u02E11", // modifier letter small l
            "OBS\u02E21", // modifier letter small s
            "OBS\u02E31", // modifier letter small x
            "OBS\u02E41", // modifier letter small reversed glottal stop
            "OBS\u02E51", // modifier letter extra-high tone bar
            "OBS\u02E61", // modifier letter high tone bar
            "OBS\u02E71", // modifier letter mid tone bar
            "OBS\u02E81", // modifier letter low tone bar
            "OBS\u02E91", // modifier letter extra-low tone bar
            "OBS\u02EA1", // modifier letter yin departing tone mark
            "OBS\u02EB1", // modifier letter yang departing tone mark
            "OBS\u02EC1", // modifier letter voicing
            "OBS\u02ED1", // modifier letter unaspirated
            "OBS\u02EE1", // modifier letter double apostrophe
            "OBS\u02EF1", // modifier letter low down arrowhead
            "OBS\u02F01", // modifier letter low up arrowhead
            "OBS\u02F11", // modifier letter low left arrowhead
            "OBS\u02F21", // modifier letter low right arrowhead
            "OBS\u02F31", // modifier letter low ring
            "OBS\u02F51", // modifier letter middle double grave accent
            "OBS\u02F61", // modifier letter middle double acute accent
            "OBS\u02F71", // modifier letter low tilde
            "OBS\u02F81", // modifier letter raised colon
            "OBS\u02F91", // modifier letter begin high tone
            "OBS\u02FA1", // modifier letter end high tone
            "OBS\u02FB1", // modifier letter begin low tone
            "OBS\u02FC1", // modifier letter end low tone
            "OBS\u02FD1", // modifier letter shelf
            "OBS\u02FE1", // modifier letter open shelf
            "OBS\u02FF1"}; // modifier letter low left arrow

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void modifierLetterVariantsAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("42.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "修饰字母变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void modifierLetterFamilyNormalizes() {
        // 修饰字母族全表 42 个 -> 42 个 '-'
        StringBuilder all = new StringBuilder("OBS");
        for (String variant : OBS1_VARIANTS) {
            all.append(variant.charAt(3));
        }
        all.append('1');
        assertEquals("OBS" + "-".repeat(42) + "1",
                LingxingOmsClient.normalizeIdentity(all.toString()));
    }

    @Test
    void nfkcDecomposingModifiersNormalizeToSingleHyphen() {
        // ʰʱʲʳʴʵʶʷʸˠˡˢˣˤ NFKC 分解为普通字母，
        // 须在 NFKC 前归一单个 '-'，不生成字母形（OBSh1）。
        for (char modifier : new char[]{'\u02B0', '\u02B1', '\u02B2',
                '\u02B3', '\u02B4', '\u02B5', '\u02B6', '\u02B7',
                '\u02B8', '\u02E0', '\u02E1', '\u02E2', '\u02E3',
                '\u02E4'}) {
            assertEquals("OBS-1",
                    LingxingOmsClient.normalizeIdentity(
                            "OBS" + modifier + "1"));
        }
        // 分解形普通字母本身为合法单号字符，保留原样不误伤
        assertEquals("OBSh1",
                LingxingOmsClient.normalizeIdentity("OBSh1"));
        // 币种两侧同口径：修饰字母币种归一
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\u02B0D"));
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\u02E5D"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS\u02B04",
                 "customerCode":"AS\u02E5D",
                 "currency":"USD",
                 "receiver":{"name":"Lǐ Nà",
                             "address":"123 \u02B0Main\u02E5 St"},
                 "items":[{"sku":"SKU\u02F81","qty":1,
                           "productName":"\u02DEgadget\u02FF \u02ECx\u02ED"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号修饰字母归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(),
                "拉取层客户码声调条归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 升位冒号归一单个连字符");
        assertEquals("Lǐ Nà", cmd.recipientName(),
                "自由文本姓名保留声调原样");
        assertEquals("123 \u02B0Main\u02E5 St", cmd.recipientAddress(),
                "自由文本地址保留修饰字母原样");
        assertEquals("\u02DEgadget\u02FF \u02ECx\u02ED",
                cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做修饰字母映射");
    }

    @Test
    void genuineQuotesNotDestroyed() {
        // 真引号 '/" 与反引号 ` 为合法单号字符，保留原样
        // （修饰字母变体已归一，不与真形混淆）。
        assertEquals("OBS'1",
                LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",
                LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",
                LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
