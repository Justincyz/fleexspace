// 文件说明：深挖八十六轮回归测试，验证 QA175 缺陷 D-175-01 修复——
// 其余修饰字母/声调符号与间距克隆符作分隔符在对照层与拉取层
// 身份字段/币种两侧归一 '-'，不拆单误报；真引号与自由文本
// 保留原样。
// 来源：qa/reports/QA核验报告-第175轮-深挖八十五轮黑盒.md。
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
 * 深挖八十六轮：QA175 缺陷 D-175-01 修复。
 * 其余修饰字母/声调符号作分隔符未归一 '-'——
 * ˺（U+02BA）/˾（U+02BE）/˿（U+02BF）/ˀ（U+02C0）/
 * ˁ（U+02C1）/˂˃˄˅（U+02C2–02C5）/ˆ（U+02C6）/
 * ˇ（U+02C7）/ˌ（U+02CC）/ˍ（U+02CD）/ˎˏ（U+02CE–02CF）/
 * ːˑ（U+02D0–02D1）/˒˓˔˕˖˗（U+02D2–02D7）；
 * 间距克隆符 ˘˙˚˛˜（U+02D8–02DC）NFKC 分解为空格+组合符
 * （OBS 1）。查口收到未归一单号拆单误报（拼音/音标复制粘贴
 * 为真实场景）。
 * 裁定口径：身份字段/币种两侧修饰字母族归一 '-'；间距克隆符
 * NFKC 分解为空格+组合符，须在 NFKC 前归一单个 '-'，不生成
 * 空格；真引号 '/" 与反引号 ` 为合法单号字符保留原样不误伤；
 * 自由文本保留原样。
 */
class LingxingDeep86Test {

    /** 修饰字母变体后均归一为 OBS-1 的写法（QA175 探针各类，
     *  含 5 个间距克隆符），共 28 类。 */
    private static final String[] OBS1_VARIANTS = {
            "OBS\u02BA1", // modifier letter double prime
            "OBS\u02BE1", // modifier letter right half ring
            "OBS\u02BF1", // modifier letter left half ring
            "OBS\u02C01", // modifier letter glottal stop
            "OBS\u02C11", // modifier letter reversed glottal stop
            "OBS\u02C21", // modifier letter left arrowhead
            "OBS\u02C31", // modifier letter right arrowhead
            "OBS\u02C41", // modifier letter up arrowhead
            "OBS\u02C51", // modifier letter down arrowhead
            "OBS\u02C61", // modifier letter circumflex accent
            "OBS\u02C71", // caron
            "OBS\u02CC1", // modifier letter low vertical line
            "OBS\u02CD1", // modifier letter low macron
            "OBS\u02CE1", // modifier letter low grave accent
            "OBS\u02CF1", // modifier letter low acute accent
            "OBS\u02D01", // modifier letter triangular colon
            "OBS\u02D11", // modifier letter half triangular colon
            "OBS\u02D21", // modifier letter centred right half ring
            "OBS\u02D31", // modifier letter centred left half ring
            "OBS\u02D41", // modifier letter up tack
            "OBS\u02D51", // modifier letter down tack
            "OBS\u02D61", // modifier letter plus sign
            "OBS\u02D71", // modifier letter minus sign
            "OBS\u02D81", // breve（间距克隆符）
            "OBS\u02D91", // dot above（间距克隆符）
            "OBS\u02DA1", // ring above（间距克隆符）
            "OBS\u02DB1", // ogonek（间距克隆符）
            "OBS\u02DC1"}; // small tilde（间距克隆符）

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
                new LocalFee(new BigDecimal("28.00"), "USD"));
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
        // 修饰字母族全表 28 个 -> 28 个 '-'
        StringBuilder all = new StringBuilder("OBS");
        for (String variant : OBS1_VARIANTS) {
            all.append(variant.charAt(3));
        }
        all.append('1');
        assertEquals("OBS" + "-".repeat(28) + "1",
                LingxingOmsClient.normalizeIdentity(all.toString()));
    }

    @Test
    void spacingClonesNormalizeToSingleHyphen() {
        // ˘˙˚˛˜ U+02D8–02DC NFKC 分解为空格+组合符，
        // 须在 NFKC 前归一单个 '-'，不生成空格。
        for (char clone : new char[]{'\u02D8', '\u02D9', '\u02DA',
                '\u02DB', '\u02DC'}) {
            assertEquals("OBS-1",
                    LingxingOmsClient.normalizeIdentity(
                            "OBS" + clone + "1"));
        }
        // 币种两侧同口径：修饰字母/间距克隆符币种归一
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\u02BAD"));
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\u02DCD"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS\u02BA4",
                 "customerCode":"AS\u02D0D",
                 "currency":"USD",
                 "receiver":{"name":"Lǐ Nà",
                             "address":"123 \u02C2Main\u02C3 St"},
                 "items":[{"sku":"SKU\u02DC1","qty":1,
                           "productName":"\u02D8gadget\u02DC \u02C6x\u02C7"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号修饰字母归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(),
                "拉取层客户码三角冒号归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 间距克隆符归一单个连字符");
        assertEquals("Lǐ Nà", cmd.recipientName(),
                "自由文本姓名保留声调原样");
        assertEquals("123 \u02C2Main\u02C3 St", cmd.recipientAddress(),
                "自由文本地址保留修饰字母原样");
        assertEquals("\u02D8gadget\u02DC \u02C6x\u02C7",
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
