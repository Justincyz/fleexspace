// 文件说明：深挖八十二轮回归测试，验证 QA171 缺陷 D-171-01 修复——
// 下划线/冒号/分号/竖线/波浪分隔符变体与切罗基/傈僳/加拿大原住民
// 同形字在对照层与拉取层身份字段/币种两侧映射归一，不拆单误报；
// 真下划线等真分隔符与自由文本保留原样。
// 来源：qa/reports/QA核验报告-第171轮-深挖八十一轮黑盒.md。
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
 * 深挖八十二轮：QA171 缺陷 D-171-01 修复。
 * 分隔符变体未归一为 '-'：﹍/﹏/＿（NFKC→_）、∶/꞉、；、｜/¦、
 * ～/∼ 查口收到 OBS_1/OBS;1/OBS|1/OBS~1 等未归一单号；
 * 切罗基 Ᏼ/Ꭵ、傈僳 ꓭ、加拿大 ᐠ 同形字未映射。
 * 裁定口径：身份字段/币种两侧补映射——变体形归一 '-'（NFKC 会
 * 分解为真 _/;/|/~ 的变体形须在 NFKC 前映射，真下划线/分号/
 * 竖线/波浪/冒号为合法单号字符保留原样不误伤），同形字回
 * 拉丁字母；自由文本保留原样。
 */
class LingxingDeep82Test {

    /** 分隔符变体/同形字后均归一为 OBS-1 的写法（QA171 探针各类）。 */
    private static final String[] OBS1_VARIANTS = {
            "OBS﹍1", // dashed low line U+FE4D
            "OBS﹏1", // wavy low line U+FE4F
            "OBS＿1", // fullwidth low line U+FF3F
            "OBS∶1", // ratio U+2236
            "OBS꞉1", // modifier letter colon U+A789
            "OBS；1", // fullwidth semicolon U+FF1B
            "OBS｜1", // fullwidth vertical line U+FF5C
            "OBS¦1", // broken bar U+00A6
            "OBS～1", // fullwidth tilde U+FF5E
            "OBS∼1", // tilde operator U+223C
            "OᏴS-1"}; // 切罗基 Yv U+13F4 冒充 B

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void separatorVariantsAndHomoglyphsAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("11.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "分隔符变体与同形字归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void homoglyphTableNormalizes() {
        // Ᏼ U+13F4→B、Ꭵ U+13A5→i、ꓭ U+A4ED→C、ᐠ U+1420→'
        assertEquals("BiC'",
                LingxingOmsClient.normalizeIdentity("ᏴᎥꓭᐠ"));
    }

    @Test
    void separatorVariantFamilyNormalizes() {
        // 分隔符变体族全表：﹍ ﹏ ＿ ∶ ꞉ ； ｜ ¦ ～ ∼ -> 十个 '-'
        assertEquals("OBS----------1",
                LingxingOmsClient.normalizeIdentity("OBS﹍﹏＿∶꞉；｜¦～∼1"));
        // 币种两侧同口径：同形字币种归一 USD（ꓭ 不冒充 S，
        // 用切罗基 Ꮪ 已映射口径交叉确认币种走同一归一）
        assertEquals("USD",
                LingxingFeeReconciliationService.normalizeCurrency("UᏚD"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OᏴS﹍4",
                 "customerCode":"ꓭSD",
                 "currency":"USD",
                 "receiver":{"name":"Ᏼhn DᎥe",
                             "address":"123﹍Main St"},
                 "items":[{"sku":"ꓭKU～1","qty":1,
                           "productName":"OᏴS gadget ﹍"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号同形字+下划线变体归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("CSD", cmd.storeCode(),
                "拉取层客户码傈僳同形字归一");
        assertEquals("CKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 同形字+波浪变体归一");
        assertEquals("Ᏼhn DᎥe", cmd.recipientName(),
                "自由文本姓名保留同形字原样");
        assertEquals("123﹍Main St", cmd.recipientAddress(),
                "自由文本地址保留下划线变体原样");
        assertEquals("OᏴS gadget ﹍", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做同形字/分隔符映射");
    }

    @Test
    void genuineSeparatorsAndNonLatinTextNotDestroyed() {
        // 真下划线/分号/竖线/波浪/冒号为合法单号字符，保留原样
        // （变体形已在 NFKC 前归一，不与真形混淆）。
        assertEquals("OBS_1",
                LingxingOmsClient.normalizeIdentity("OBS_1"));
        assertEquals("OBS;1",
                LingxingOmsClient.normalizeIdentity("OBS;1"));
        assertEquals("OBS|1",
                LingxingOmsClient.normalizeIdentity("OBS|1"));
        assertEquals("OBS~1",
                LingxingOmsClient.normalizeIdentity("OBS~1"));
        assertEquals("OBS:1",
                LingxingOmsClient.normalizeIdentity("OBS:1"));
        // 无拉丁同形字的切罗基/傈僳字母不在映射表内，保留原样
        // （ᏸ 切罗基 Ye U+13F8、꓿ 傈僳 Tone Mya Ti U+A4FF）。
        assertEquals("ᏸ-2",
                LingxingOmsClient.normalizeIdentity("ᏸ-2"));
        assertEquals("꓿-3",
                LingxingOmsClient.normalizeIdentity("꓿-3"));
    }
}
