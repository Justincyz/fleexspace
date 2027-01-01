// 文件说明：深挖七十三轮回归测试，验证 QA162 缺陷 D-162-01 修复——
// Unicode Cf 格式字符族（及 Mn 类的组合连接符/变体选择符）填充在
// 对照层与拉取层两侧同口径归一，不拆单误报；自由文本内部合法
// 连接符保留。来源：qa/reports/QA核验报告-第162轮-深挖七十二轮黑盒.md。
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
 * 深挖七十三轮：QA162 缺陷 D-162-01 修复。
 * 不可见格式字符族（Cf 类：软连字符 U+00AD、阿拉伯字母标记 U+061C、
 * 蒙古元音分隔符 U+180E、方向标记 U+200E/U+200F、方向嵌入
 * U+202A/U+202C、方向隔离 U+2066/U+2069；Mn 类：组合连接符
 * U+034F、变体选择符 U+FE0F）须同口径归一：对照层单号/币种
 * 两侧、拉取层 text() 一致，同单不得拆单误报；纯格式字符视同
 * 缺失。身份字段内部格式字符亦去除（无合法语义）；自由文本
 * （品名/姓名）内部连接符保留（波斯语/阿拉伯语合法语义）。
 */
class LingxingDeep73Test {

    /** QA162 探针 11 类填充字符。 */
    private static final String[] PADDING = {
            "\u00AD", "\u034F", "\u061C", "\u180E", "\u200E", "\u200F",
            "\u202A", "\u202C", "\u2066", "\u2069", "\uFE0F"};

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void formatCharPaddedOrderNoAggregatesAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String pad : PADDING) {
            fees.add(fee(pad + "OBS-1" + pad, "1.00", "USD"));
        }
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("11.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                        exceptions::add);
        assertEquals(1, result.ordersCompared(), "格式字符归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void formatCharPaddedCurrencyNormalizesBothSides() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-2", "10.00", "\u202Ausd\u2069"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), "\u00ADUSD\uFE0F")),
                        exceptions::add);
        assertEquals(1, result.matched());
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pureFormatCharCurrencyTreatedAsMissing() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-3", "10.00", "\u200E\u2066"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched(), "纯格式字符币种视同缺失");
        assertEquals(1, exceptions.size());
    }

    @Test
    void internalFormatCharInIdentityRemovedButFreeTextJoinerKept()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS\\u200E-4","customerCode":"CU\\u00ADST",
                 "currency":"U\\u2066SD",
                 "receiver":{"name":"A\\u200CB"},
                 "items":[{"sku":"SK\\u034FU","qty":1,
                           "productName":"P\\u200DQ"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(), "身份字段内部格式字符去除");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode());
        assertEquals("USD", cmd.declaredCurrency());
        assertEquals("SKU", cmd.lines().get(0).externalSku());
        assertEquals("A\u200CB", cmd.recipientName(),
                "自由文本内部零宽非连接符保留合法语义");
        assertEquals("P\u200DQ", cmd.lines().get(0).declaredName(),
                "自由文本内部零宽连接符保留合法语义");
    }

    @Test
    void pureFormatCharOrderNoRejectedAtMapping() throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree(
                "{\"outboundOrderNo\":\"\\u202A\\u2069\",\"items\":[]}");
        assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> LingxingOmsClient.mapOrder(node),
                "纯格式字符单号视同缺失明示拒绝");
    }
}
