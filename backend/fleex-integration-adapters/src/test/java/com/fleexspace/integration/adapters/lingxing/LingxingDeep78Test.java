// 文件说明：深挖七十八轮回归测试，验证 QA167 缺陷 D-167-01 修复——
// 亚美尼亚/科普特同形字、连字符族在对照层与拉取层身份字段/币种
// 两侧映射归一，不拆单误报；希腊月形 Sigma Ϲ/ϲ 在 NFKC 前映射
// C/c（真 Σ/ς 保留原样）；自由文本保留原样。
// 来源：qa/reports/QA核验报告-第167轮-深挖七十七轮黑盒.md。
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
 * 深挖七十八轮：QA167 缺陷 D-167-01 修复。
 * 其余文字系统同形字与连字符变体未归一：亚美尼亚 Օ/օ、科普特
 * Ⲟ/ⲟ 冒充 O/o，连字符变体 –/‐/−/— 未归一为 '-'，希腊 Ϲ/ϲ
 * 虽在 Deep77 映射表内但 NFKC 先分解为 Σ/ς 永不命中。
 * 裁定口径：身份字段/币种两侧补映射——Ϲ/ϲ 在 NFKC 前映射 C/c
 * （真 Σ/ς 无拉丁同形语义，保留原样不误伤合法希腊身份文本），
 * 亚美尼亚/科普特同形字与连字符族归一；自由文本保留原样。
 */
class LingxingDeep78Test {

    /** 同形字/连字符变体后均归一为 OBS-1 的写法（QA167 探针各类）。 */
    private static final String[] OBS1_VARIANTS = {
            "ՕBS-1", // 亚美尼亚大写 Oh U+0555 冒充 O
            "ⲞBS-1", // 科普特大写 O U+2C9E 冒充 O
            "OBS–1", // en dash U+2013
            "OBS‐1", // hyphen U+2010
            "OBS−1", // minus U+2212
            "OBS—1"}; // em dash U+2014

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void armenianCopticAndHyphenVariantsAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("6.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "亚美尼亚/科普特同形字与连字符变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void lunateSigmaMapsBeforeNfkcButGenuineSigmaKept() {
        // Ϲ U+03F9 / ϲ U+03F2 月形 Sigma 形似 C/c，须 NFKC 前映射，
        // 否则 NFKC 先分解为 Σ/ς 永不命中（QA167 死代码实证）。
        assertEquals("CKU-2",
                LingxingOmsClient.normalizeIdentity("ϹKU-2"));
        assertEquals("cku-2",
                LingxingOmsClient.normalizeIdentity("ϲku-2"));
        // 真 Σ U+03A3 / ς U+03C2 无拉丁同形语义，保留原样，
        // 不得为修 Ϲ 而把合法希腊身份文本误映射为 C/c。
        assertEquals("ΣKU-2",
                LingxingOmsClient.normalizeIdentity("ΣKU-2"));
        assertEquals("ςku-2",
                LingxingOmsClient.normalizeIdentity("ςku-2"));
    }

    @Test
    void armenianCopticTableAndHyphenFamilyNormalize() {
        // 亚美尼亚/科普特同形字：ՕօⲞⲟ -> OoOo
        assertEquals("OoOo",
                LingxingOmsClient.normalizeIdentity("ՕօⲞⲟ"));
        // 连字符族全表：‐ ‑ ‒ – — ― − ⁃ ֊ ﹘ -> 九个 '-'
        // （U+2010/U+2011/U+2012/U+2013/U+2014/U+2015/U+2212/
        //   U+2043/U+058A/U+FE58 共十个，U+2011 与 U+FE58 经
        //   NFKC 分别分解为 U+2010/U+2014 后同口径归一）
        assertEquals("OBS----------1",
                LingxingOmsClient.normalizeIdentity(
                        "OBS‐‑‒–—―−⁃֊﹘1"));
        assertEquals("USD",
                LingxingFeeReconciliationService.normalizeCurrency("USD"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"ՕBS–4",
                 "customerCode":"ϹUST",
                 "currency":"USD",
                 "receiver":{"name":"Օhn Dօe",
                             "address":"123–Main St"},
                 "items":[{"sku":"ⲞKU—1","qty":1,
                           "productName":"ՕBS gadget ϲ"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号亚美尼亚同形字+en dash 归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode(),
                "拉取层客户码月形 Sigma 归一");
        assertEquals("OKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 科普特同形字+em dash 归一");
        assertEquals("Օhn Dօe", cmd.recipientName(),
                "自由文本姓名保留亚美尼亚原样");
        assertEquals("123–Main St", cmd.recipientAddress(),
                "自由文本地址保留 en dash 原样");
        assertEquals("ՕBS gadget ϲ", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做同形字/连字符映射");
    }

    @Test
    void genuineNonLatinIdentityTextNotDestroyed() {
        // 无拉丁同形字的亚美尼亚/科普特字母不在映射表内，保留原样。
        assertEquals("ԺԼ-2",
                LingxingOmsClient.normalizeIdentity("ԺԼ-2"));
        // Ⲫ Fi 深挖七十九轮 D-168-01 起归一希腊 Φ，Ⲱ 仍保留。
        assertEquals("ⲰΦ-3",
                LingxingOmsClient.normalizeIdentity("ⲰⲪ-3"));
    }
}
