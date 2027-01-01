// 文件说明：深挖八十五轮回归测试，验证 QA174 缺陷 D-174-01 修复——
// 重音/声调修饰符、装饰引号、三重/四重 prime 作分隔符在对照层
// 与拉取层身份字段/币种两侧归一 '-'，不拆单误报；真引号与
// 自由文本保留原样。
// 来源：qa/reports/QA核验报告-第174轮-深挖八十四轮黑盒.md。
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
 * 深挖八十五轮：QA174 缺陷 D-174-01 修复。
 * 重音/声调修饰符 ˈ（U+02C8）/ˊ（U+02CA）/ˋ（U+02CB）/
 * ˝（U+02DD）/ˉ（U+02C9）/˴（U+02F4）、装饰引号
 * ❟（U+275F）/❠（U+2760）、三重/四重 prime
 * ‴（U+2034）/⁗（U+2057）作分隔符未归一 '-'，查口收到
 * OBSˈ1 等未归一单号拆单误报（拼音/音标复制粘贴、装饰排版
 * 为真实场景）。
 * 裁定口径：身份字段/币种两侧修饰符/装饰引号族归一 '-'；
 * 三重/四重 prime NFKC 分解为三个/四个 prime、双锐音符 ˝
 * 分解为空格+组合符，须在 NFKC 前归一单个 '-'，不生成
 * 多连字符/空格；真引号 '/" 与反引号 `
 * 为合法单号字符保留原样不误伤；自由文本保留原样。
 */
class LingxingDeep85Test {

    /** 修饰符变体后均归一为 OBS-1 的写法（QA174 探针各类）。 */
    private static final String[] OBS1_VARIANTS = {
            "OBSˈ1", // modifier letter vertical line U+02C8
            "OBSˊ1", // modifier letter acute accent U+02CA
            "OBSˋ1", // modifier letter grave accent U+02CB
            "OBS˝1", // double acute accent U+02DD
            "OBSˉ1", // modifier letter macron U+02C9
            "OBS˴1", // modifier letter middle grave U+02F4
            "OBS❟1", // heavy low single comma ornament U+275F
            "OBS❠1"}; // heavy low double comma ornament U+2760

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void modifierVariantsAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("8.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "修饰符变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void modifierFamilyNormalizes() {
        // 修饰符/装饰引号族全表：ˈˊˋ˝ˉ˴❟❠ 共 8 个 -> 8 个 '-'
        assertEquals("OBS" + "-".repeat(8) + "1",
                LingxingOmsClient.normalizeIdentity(
                        "OBSˈˊˋ˝ˉ˴❟❠1"));
    }

    @Test
    void tripleQuadruplePrimeNormalizesToSingleHyphen() {
        // ‴ U+2034 / ⁗ U+2057 NFKC 分解为三个/四个 prime，
        // 须在 NFKC 前归一单个 '-'，不生成多连字符。
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS‴1"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS⁗1"));
        // 币种两侧同口径：修饰符币种归一
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency("UˈD"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBSˈ4",
                 "customerCode":"AS❠D",
                 "currency":"USD",
                 "receiver":{"name":"Lǐ Nà",
                             "address":"123 ˈMainˉ St"},
                 "items":[{"sku":"SKU‴1","qty":1,
                           "productName":"❟gadget❠ ˊxˋ"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号修饰符归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(),
                "拉取层客户码装饰引号归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 三重 prime 归一单个连字符");
        assertEquals("Lǐ Nà", cmd.recipientName(),
                "自由文本姓名保留声调原样");
        assertEquals("123 ˈMainˉ St", cmd.recipientAddress(),
                "自由文本地址保留修饰符原样");
        assertEquals("❟gadget❠ ˊxˋ", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做修饰符映射");
    }

    @Test
    void genuineQuotesNotDestroyed() {
        // 真引号 '/" 与反引号 ` 为合法单号字符，保留原样
        // （修饰符/装饰引号变体已归一，不与真形混淆）。
        assertEquals("OBS'1",
                LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",
                LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",
                LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
