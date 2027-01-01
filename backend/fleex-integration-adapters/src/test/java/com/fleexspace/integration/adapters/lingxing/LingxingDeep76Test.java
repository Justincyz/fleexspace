// 文件说明：深挖七十六轮回归测试，验证 QA165 缺陷 D-165-01 修复——
// 全角/兼容字符（全角单号、全角币种、半角片假名等）在对照层与
// 拉取层身份字段/币种两侧 NFKC 归一，不拆单误报；自由文本
// （品名/姓名/地址）保留原样，不做 NFKC。
// 来源：qa/reports/QA核验报告-第165轮-深挖七十五轮黑盒.md。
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
 * 深挖七十六轮：QA165 缺陷 D-165-01 修复。
 * 全角/兼容字符未做 NFKC 归一：全角单号「ＯＢＳ－１」对半角 OBS-1、
 * 全角币种「ＵＳＤ」对 USD、半角片假名「ｶﾞ」对「ガ」均拆判误报。
 * 中文输入法全角误输为真实场景。裁定口径：身份字段/币种两侧
 * NFKC 归一（对照层与拉取层一致）；自由文本保留原样不归一。
 */
class LingxingDeep76Test {

    /** NFKC 后均归一为 OBS-1 的兼容写法。 */
    private static final String[] OBS1_VARIANTS = {
            "ＯＢＳ－１", // 全角字母/连字符/数字（QA165 探针）
            "ＯＢＳ-1", // 全半角混排
            "OBS－１", // 全角连字符与数字
            "ⓄⒷⓈ-①", // 带圈字母与带圈数字
            "OBS-¹"}; // 上标数字

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void fullwidthAndCompatibilityOrderNoAggregatesAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("5.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "全角/兼容写法 NFKC 归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void fullwidthCurrencyNormalizesBothSides() {
        List<String> exceptions = new ArrayList<>();
        // 领星侧全角大写、本地侧半角，NFKC+大写后同为 USD；
        // 反向（领星全角小写对本地半角大写）同口径。
        var fees = List.of(fee("OBS-2", "10.00", "ＵＳＤ"),
                fee("OBS-2B", "10.00", "ｕｓｄ"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), "USD")),
                        exceptions::add);
        assertEquals(2, result.matched());
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void halfwidthKatakanaOrderNoAggregatesWithFullwidth() {
        List<String> exceptions = new ArrayList<>();
        // QA165 探针：半角片假名「ｶﾞ」对全角「ガ」。
        var fees = List.of(fee("ｶﾞ-3", "10.00", "USD"));
        List<String> lookedUp = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.of(
                            new LocalFee(new BigDecimal("10.00"), "USD"));
                }, exceptions::add);
        assertEquals(List.of("ガ-3"), lookedUp,
                "查口收到 NFKC 归一后全角片假名单号");
        assertEquals(1, result.matched(), "半角片假名 NFKC 归一后同单对照");
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void identityFieldsNfkcNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"ＯＢＳ－４",
                 "customerCode":"ＣＵＳＴ",
                 "currency":"ＵＳＤ",
                 "receiver":{"name":"Ｊｏｈｎ Ｄｏｅ",
                             "address":"１２３ Ｍａｉｎ Ｓｔ"},
                 "items":[{"sku":"ｶﾞ-ＳＫＵ","qty":1,
                           "productName":"ｶﾞジェット ＡＢＣ"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号全角 NFKC 归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode(), "拉取层客户码全角 NFKC 归一");
        assertEquals("USD", cmd.declaredCurrency(),
                "拉取层币种全角 NFKC 归一");
        assertEquals("ガ-SKU", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 半角片假名/全角 NFKC 归一");
        assertEquals("Ｊｏｈｎ Ｄｏｅ", cmd.recipientName(),
                "自由文本姓名保留全角原样");
        assertEquals("１２３ Ｍａｉｎ Ｓｔ", cmd.recipientAddress(),
                "自由文本地址保留全角原样");
        assertEquals("ｶﾞジェット ＡＢＣ", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做 NFKC");
    }

    @Test
    void romanNumeralAndLigatureIdentityNormalized() {
        // 罗马数字 Ⅷ→VIII、连字 ﬁ→fi，同属兼容字符族。
        assertEquals("OBS-VIII",
                LingxingOmsClient.normalizeIdentity("OBS-Ⅷ"));
        assertEquals("file-1",
                LingxingOmsClient.normalizeIdentity("ﬁle-1"));
        assertEquals("USD",
                LingxingFeeReconciliationService.normalizeCurrency("ＵＳＤ"));
    }
}
