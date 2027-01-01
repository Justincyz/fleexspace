// 文件说明：深挖七十七轮回归测试，验证 QA166 缺陷 D-166-01 修复——
// 西里尔/希腊同形字与阿拉伯-印度数字在对照层与拉取层身份字段/币种
// 两侧映射归一，不拆单误报；自由文本（品名/姓名/地址）保留原样。
// 来源：qa/reports/QA核验报告-第166轮-深挖七十六轮黑盒.md。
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
 * 深挖七十七轮：QA166 缺陷 D-166-01 修复。
 * 同形异义字与阿拉伯-印度数字未归一：西里尔「ОВЅ-1」、希腊
 * Omicron「ΟBS-1」、阿拉伯-印度数字「OBS-١」、扩展阿拉伯-印度
 * 数字「OBS-۱」对 OBS-1 均拆判误报（NFKC 不处理跨文字系统
 * 同形字，复制粘贴/输入法误切键盘布局为真实场景）。
 * 裁定口径：身份字段/币种两侧同形字映射归一（对照层与拉取层
 * 一致）；自由文本保留原样不映射。
 */
class LingxingDeep77Test {

    /** 同形字/异体数字后均归一为 OBS-1 的写法（QA166 探针四类）。 */
    private static final String[] OBS1_VARIANTS = {
            "ОВЅ-1", // 西里尔 О U+041E / В U+0412 / Ѕ U+0405
            "ΟBS-1", // 希腊 Omicron U+039F
            "OBS-١", // 阿拉伯-印度数字一 U+0661
            "OBS-۱"}; // 扩展阿拉伯-印度数字一 U+06F1

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void homoglyphAndArabicIndicOrderNoAggregatesAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("4.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "同形字/阿拉伯-印度数字归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void homoglyphCurrencyNormalizesBothSides() {
        List<String> exceptions = new ArrayList<>();
        // 领星侧西里尔 Ѕ 冒充 S、希腊 Ε 冒充 E；本地侧反向同口径。
        var fees = List.of(fee("OBS-2", "10.00", "UЅD"),
                fee("OBS-2B", "10.00", "ΕUR"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(no.endsWith("2B")
                        ? new LocalFee(new BigDecimal("10.00"), "ЕUR")
                        : new LocalFee(new BigDecimal("10.00"), "USD")),
                        exceptions::add);
        assertEquals(2, result.matched());
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void cyrillicGreekLetterTableAndDecimalDigitsNormalize() {
        // 西里尔大写同形字全表：АВ СЕНКМОРТХЅІЈ -> ABCEHKMOPTXSIJ
        assertEquals("ABCEHKMOPTXSIJ",
                LingxingOmsClient.normalizeIdentity(
                        "АВСЕНКМОРТХЅІЈ"));
        // 西里尔小写同形字：аеорсхуѕіјһ -> aeopcxy sijh（无空格）
        assertEquals("aeopcxysijh",
                LingxingOmsClient.normalizeIdentity(
                        "аеорсхуѕіјһ"));
        // 希腊大写同形字：ΑΒΕΖΗΙΚΜΝΟΡΤΧ -> ABEZHIKMNOPTX
        assertEquals("ABEZHIKMNOPTX",
                LingxingOmsClient.normalizeIdentity(
                        "ΑΒΕΖΗΙΚΜΝΟΡΤΧ"));
        // 希腊小写同形字：αορνχι -> aopvxi
        assertEquals("aopvxi",
                LingxingOmsClient.normalizeIdentity("αορνχι"));
        // 阿拉伯-印度与扩展阿拉伯-印度数字全表 0-9
        assertEquals("0123456789",
                LingxingOmsClient.normalizeIdentity(
                        "٠١٢٣٤٥٦٧٨٩"));
        assertEquals("0123456789",
                LingxingOmsClient.normalizeIdentity(
                        "۰۱۲۳۴۵۶۷۸۹"));
        assertEquals("USD",
                LingxingFeeReconciliationService.normalizeCurrency("UЅD"));
    }

    @Test
    void identityFieldsHomoglyphNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"ОВЅ-٤",
                 "customerCode":"СUЅТ",
                 "currency":"UЅD",
                 "receiver":{"name":"Јоhn Dое",
                             "address":"١٢٣ Main St"},
                 "items":[{"sku":"ЅКU-١","qty":1,
                           "productName":"ОВЅ gadget α"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号西里尔同形字+阿拉伯-印度数字归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode(), "拉取层客户码同形字归一");
        assertEquals("USD", cmd.declaredCurrency(),
                "拉取层币种同形字归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 同形字+阿拉伯-印度数字归一");
        assertEquals("Јоhn Dое", cmd.recipientName(),
                "自由文本姓名保留西里尔原样");
        assertEquals("١٢٣ Main St", cmd.recipientAddress(),
                "自由文本地址保留阿拉伯-印度数字原样");
        assertEquals("ОВЅ gadget α", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做同形字映射");
    }

    @Test
    void genuineNonLatinIdentityTextNotDestroyed() {
        // 无拉丁同形字的西里尔/希腊字母不在映射表内，保留原样，
        // 不得把合法非拉丁身份文本清空或乱映射。
        assertEquals("ЖДЛ-2",
                LingxingOmsClient.normalizeIdentity("ЖДЛ-2"));
        assertEquals("ΩΨ-3",
                LingxingOmsClient.normalizeIdentity("ΩΨ-3"));
    }
}
