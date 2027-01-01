// 文件说明：深挖八十轮回归测试，验证 QA169 缺陷 D-169-01 修复——
// 切罗基/傈僳/加拿大原住民其余同形字与圆点分隔符族在对照层与
// 拉取层身份字段/币种两侧映射归一，不拆单误报；自由文本保留原样。
// 来源：qa/reports/QA核验报告-第169轮-深挖七十九轮黑盒.md。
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
 * 深挖八十轮：QA169 缺陷 D-169-01 修复。
 * 其余同形字与圆点分隔符未归一：切罗基 Ꮟ/Ꮎ/Ꮪ/Ꮯ、傈僳 ꓠ、
 * 加拿大原住民 ᐯ 冒充拉丁字母；分隔符 •/∙/⋅/՝/⸱/╲/∖ 未归一。
 * 裁定口径：身份字段/币种两侧补映射——同形字回拉丁字母
 * （Unicode confusables 口径：Ꮟ→b、Ꮎ→O、Ꮪ→S、Ꮯ→C、ꓠ→N、
 * ᐯ→V），圆点/斜杠分隔符族归一 '-'；自由文本保留原样。
 */
class LingxingDeep80Test {

    /** 同形字/分隔符变体后均归一为 OBS-1 的写法（QA169 探针各类）。 */
    private static final String[] OBS1_VARIANTS = {
            "ᎾBS-1", // 切罗基 Na U+13BE 冒充 O
            "OBᏚ-1", // 切罗基 Du U+13DA 冒充 S
            "OBS•1", // bullet U+2022
            "OBS∙1", // bullet operator U+2219
            "OBS⋅1", // dot operator U+22C5
            "OBS՝1", // 亚美尼亚逗号 U+055D
            "OBS⸱1", // word separator middle dot U+2E31
            "OBS╲1", // box drawings diagonal U+2572
            "OBS∖1"}; // set minus U+2216

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void cherokeeAndDotSeparatorVariantsAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("9.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "切罗基同形字与圆点分隔符变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void homoglyphTableNormalizes() {
        // 切罗基 Ꮟ U+13CF→b、Ꮎ U+13BE→O、Ꮪ U+13DA→S、
        // Ꮯ U+13DF→C；傈僳 ꓠ U+A4E0→N；加拿大原住民
        // ᐯ U+142F→V（Unicode confusables 口径）
        assertEquals("bOSCNV",
                LingxingOmsClient.normalizeIdentity("ᏏᎾᏚᏟꓠᐯ"));
    }

    @Test
    void dotSeparatorFamilyNormalizes() {
        // 圆点/斜杠分隔符族全表：• ∙ ⋅ ՝ ⸱ ╲ ∖ -> 七个 '-'
        assertEquals("OBS-------1",
                LingxingOmsClient.normalizeIdentity("OBS•∙⋅՝⸱╲∖1"));
        // 币种两侧同口径：切罗基同形字币种归一 USD
        assertEquals("USD",
                LingxingFeeReconciliationService.normalizeCurrency("UᏚD"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"ᎾBᏚ•4",
                 "customerCode":"ꓠSD",
                 "currency":"USD",
                 "receiver":{"name":"ꓠhn DᎾe",
                             "address":"123•Main St"},
                 "items":[{"sku":"ᏟKU╲1","qty":1,
                           "productName":"ᎾBS gadget •"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号切罗基同形字+圆点分隔符归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("NSD", cmd.storeCode(),
                "拉取层客户码傈僳同形字归一");
        assertEquals("CKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 切罗基同形字+斜杠归一");
        assertEquals("ꓠhn DᎾe", cmd.recipientName(),
                "自由文本姓名保留傈僳/切罗基原样");
        assertEquals("123•Main St", cmd.recipientAddress(),
                "自由文本地址保留圆点原样");
        assertEquals("ᎾBS gadget •", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做同形字/分隔符映射");
    }

    @Test
    void genuineNonLatinIdentityTextNotDestroyed() {
        // 无拉丁同形字的切罗基/傈僳/加拿大原住民字母不在映射表内，
        // 保留原样（ᏸ 切罗基小写 Ye、꓿ 傈僳句号、ᐁ 加拿大原住民 E）。
        assertEquals("ᏸ-2",
                LingxingOmsClient.normalizeIdentity("ᏸ-2"));
        assertEquals("꓿-3",
                LingxingOmsClient.normalizeIdentity("꓿-3"));
        assertEquals("ᐁ-4",
                LingxingOmsClient.normalizeIdentity("ᐁ-4"));
    }
}
