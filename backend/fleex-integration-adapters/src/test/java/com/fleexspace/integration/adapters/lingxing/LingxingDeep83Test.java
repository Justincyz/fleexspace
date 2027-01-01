// 文件说明：深挖八十三轮回归测试，验证 QA172 缺陷 D-172-01 修复——
// 斜线/反斜线/全角冒号分隔符变体与傈僳/加拿大原住民同形字在对照层
// 与拉取层身份字段/币种两侧映射归一，不拆单误报；真斜线/反斜线/
// 冒号与自由文本保留原样。
// 来源：qa/reports/QA核验报告-第172轮-深挖八十二轮黑盒.md。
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
 * 深挖八十三轮：QA172 缺陷 D-172-01 修复。
 * 斜线/反斜线/全角冒号等分隔符变体未归一为 '-'：／（U+FF0F，
 * NFKC→/）、⧸（U+29F8）、＼（U+FF3C，NFKC→\）、⧵（U+29F5）、
 * ：（U+FF1A，NFKC→:）、﹕（U+FE55，NFKC→:）查口收到 OBS/1、
 * OBS\1、OBS:1 等未归一单号；傈僳 ꓬ（U+A4EC）、加拿大
 * ᐟ（U+141F）/ᗷ（U+15F7）、ꓮ（U+A4EE）同形字未映射。
 * 裁定口径：身份字段/币种两侧补映射——变体形归一 '-'（NFKC 会
 * 分解为真 / \ : 的变体形须在 NFKC 前映射，真斜线/反斜线/冒号
 * 为合法单号字符保留原样不误伤），同形字回拉丁字母
 * （ꓬ 形似 Y、ᗷ 形似 B、ꓮ 形似 A、ᐟ 形似 '，Unicode
 * confusables 口径）；自由文本保留原样。
 */
class LingxingDeep83Test {

    /** 分隔符变体/同形字后均归一为 OBS-1 的写法（QA172 探针各类）。 */
    private static final String[] OBS1_VARIANTS = {
            "OBS／1", // fullwidth solidus U+FF0F
            "OBS⧸1", // big solidus U+29F8
            "OBS＼1", // fullwidth reverse solidus U+FF3C
            "OBS⧵1", // reverse solidus operator U+29F5
            "OBS：1", // fullwidth colon U+FF1A
            "OBS﹕1", // small colon U+FE55
            "OᗷS-1"}; // 加拿大 Carrier Khe U+15F7 冒充 B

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
                new LocalFee(new BigDecimal("7.00"), "USD"));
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
        // ꓬ U+A4EC→Y、ᐟ U+141F→'、ᗷ U+15F7→B、ꓮ U+A4EE→A
        assertEquals("Y'BA",
                LingxingOmsClient.normalizeIdentity("ꓬᐟᗷꓮ"));
    }

    @Test
    void separatorVariantFamilyNormalizes() {
        // 分隔符变体族全表：／ ⧸ ＼ ⧵ ： ﹕ -> 六个 '-'
        assertEquals("OBS------1",
                LingxingOmsClient.normalizeIdentity("OBS／⧸＼⧵：﹕1"));
        // 币种两侧同口径：同形字币种归一 USD（切罗基 Ꮪ 已映射
        // 口径交叉确认币种走同一归一）
        assertEquals("USD",
                LingxingFeeReconciliationService.normalizeCurrency("UᏚD"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OᗷS／4",
                 "customerCode":"ꓮSD",
                 "currency":"USD",
                 "receiver":{"name":"ꓬhn Dᐟe",
                             "address":"123／Main St"},
                 "items":[{"sku":"ꓮKU：1","qty":1,
                           "productName":"OᗷS gadget ／"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号同形字+斜线变体归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("ASD", cmd.storeCode(),
                "拉取层客户码傈僳同形字归一");
        assertEquals("AKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 同形字+全角冒号归一");
        assertEquals("ꓬhn Dᐟe", cmd.recipientName(),
                "自由文本姓名保留同形字原样");
        assertEquals("123／Main St", cmd.recipientAddress(),
                "自由文本地址保留斜线变体原样");
        assertEquals("OᗷS gadget ／", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做同形字/分隔符映射");
    }

    @Test
    void genuineSeparatorsAndNonLatinTextNotDestroyed() {
        // 真斜线/反斜线/冒号为合法单号字符，保留原样
        // （变体形已在 NFKC 前归一，不与真形混淆）。
        assertEquals("OBS/1",
                LingxingOmsClient.normalizeIdentity("OBS/1"));
        assertEquals("OBS\\1",
                LingxingOmsClient.normalizeIdentity("OBS\\1"));
        assertEquals("OBS:1",
                LingxingOmsClient.normalizeIdentity("OBS:1"));
        // 无拉丁同形字的傈僳/加拿大字母不在映射表内，保留原样
        // （꓿ 傈僳 Tone Mya Ti U+A4FF、ᐁ 加拿大 Wi U+1401）。
        assertEquals("꓿-2",
                LingxingOmsClient.normalizeIdentity("꓿-2"));
        assertEquals("ᐁ-3",
                LingxingOmsClient.normalizeIdentity("ᐁ-3"));
    }
}
