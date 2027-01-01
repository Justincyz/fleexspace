// 文件说明：深挖八十四轮回归测试，验证 QA173 缺陷 D-173-01 修复——
// 弯引号/撇号变体作分隔符在对照层与拉取层身份字段/币种两侧归一
// '-'，不拆单误报；真引号与自由文本保留原样。
// 来源：qa/reports/QA核验报告-第173轮-深挖八十三轮黑盒.md。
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
 * 深挖八十四轮：QA173 缺陷 D-173-01 修复。
 * 弯引号/撇号变体 ‘（U+2018）’（U+2019）“（U+201C）”
 * （U+201D）ʼ（U+02BC）作分隔符未归一 '-'，查口收到 OBS‘1
 * 等未归一单号拆单误报（Word/聊天复制粘贴、中文输入法弯引号
 * 为真实场景）。
 * 裁定口径：身份字段/币种两侧弯引号族归一 '-'（含低位/反转
 * 引号 ‚‛„‟、修饰撇号 ʹʻʽ、prime ′‵ 与双 prime ″‶、
 * 尖引号 ‹›«»、直角引号 「」『』及半角 ｢｣、装饰引号
 * ❛❜❝❞；双 prime NFKC 分解为两个 prime，须在 NFKC 前
 * 归一单个 '-'），真引号 '/" 与反引号 ` 为合法单号字符
 * 保留原样不误伤；自由文本保留原样。
 */
class LingxingDeep84Test {

    /** 弯引号变体后均归一为 OBS-1 的写法（QA173 探针各类）。 */
    private static final String[] OBS1_VARIANTS = {
            "OBS‘1", // left single quotation U+2018
            "OBS’1", // right single quotation U+2019
            "OBS“1", // left double quotation U+201C
            "OBS”1", // right double quotation U+201D
            "OBSʼ1", // modifier letter apostrophe U+02BC
            "OBS‚1", // single low-9 quotation U+201A
            "OBS„1"}; // double low-9 quotation U+201E

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void curlyQuoteVariantsAggregateAsOneOrder() {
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
                "弯引号变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void curlyQuoteFamilyNormalizes() {
        // 弯引号族全表：‘’‚‛“”„‟ʼʹʻʽ′‵‹›«»「」『』❛❜❝❞
        // 共 26 个 -> 26 个 '-'
        assertEquals("OBS" + "-".repeat(26) + "1",
                LingxingOmsClient.normalizeIdentity(
                        "OBS‘’‚‛“”„‟ʼʹʻʽ′‵‹›«»「」『』❛❜❝❞1"));
        // 半角直角引号 ｢｣ 经 NFKC 分解为 「」 后同口径命中
        assertEquals("OBS--1",
                LingxingOmsClient.normalizeIdentity("OBS｢｣1"));
    }

    @Test
    void doublePrimeNormalizesToSingleHyphen() {
        // ″ U+2033 / ‶ U+2036 NFKC 分解为两个 prime，
        // 须在 NFKC 前归一单个 '-'，不生成双连字符。
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS″1"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS‶1"));
        // 币种两侧同口径：弯引号币种归一（切罗基 Ꮪ 已映射
        // 口径交叉确认币种走同一归一）
        assertEquals("USD",
                LingxingFeeReconciliationService.normalizeCurrency("UᏚD"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS‘4",
                 "customerCode":"AS”D",
                 "currency":"USD",
                 "receiver":{"name":"John O’Neil",
                             "address":"123 “Main” St"},
                 "items":[{"sku":"SKUʼ1","qty":1,
                           "productName":"“gadget” ‘x’"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号弯引号归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(),
                "拉取层客户码弯引号归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 撇号变体归一");
        assertEquals("John O’Neil", cmd.recipientName(),
                "自由文本姓名保留弯撇号原样");
        assertEquals("123 “Main” St", cmd.recipientAddress(),
                "自由文本地址保留弯引号原样");
        assertEquals("“gadget” ‘x’", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做弯引号映射");
    }

    @Test
    void genuineQuotesNotDestroyed() {
        // 真引号 '/" 与反引号 ` 为合法单号字符，保留原样
        // （弯引号变体已归一，不与真形混淆）。
        assertEquals("OBS'1",
                LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",
                LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",
                LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
