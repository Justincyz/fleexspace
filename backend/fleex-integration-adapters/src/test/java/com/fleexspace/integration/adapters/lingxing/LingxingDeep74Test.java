// 文件说明：深挖七十四轮回归测试，验证 QA163 缺陷 D-163-01 修复——
// 增补平面不可见字符（按 code point 判定 Cf/Mn）、Cc 控制字符与
// 空白冒充字符族填充在对照层与拉取层两侧同口径归一，不拆单误报；
// 自由文本内部合法增补平面字符与组合记号保留。
// 来源：qa/reports/QA核验报告-第163轮-深挖七十三轮黑盒.md。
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
 * 深挖七十四轮：QA163 缺陷 D-163-01 修复。
 * 增补平面不可见字符（语言标签 U+E0001、标签空格 U+E0020 为 Cf 类，
 * 增补变体选择符 U+E0100 为 Mn 类；char 逐字判定 type=SURROGATE
 * 漏检，须按 code point 判定）、Cc 控制字符（U+0001/U+007F/U+0085）、
 * 空白冒充字符（Hangul 填充 U+3164、盲文空白 U+2800、对象替换符
 * U+FFFC）须同口径归一：对照层单号/币种两侧、拉取层一致，
 * 同单不得拆单误报；纯填充字符视同缺失。身份字段内部亦去除；
 * 自由文本内部合法增补平面字符（表情等）与组合记号保留。
 */
class LingxingDeep74Test {

    /** QA163 探针 9 类填充字符（前三类为增补平面代理对）。 */
    private static final String[] PADDING = {
            "\uDB40\uDC01", // U+E0001 语言标签 Cf
            "\uDB40\uDC20", // U+E0020 标签空格 Cf
            "\uDB40\uDD00", // U+E0100 增补变体选择符 Mn
            "\u0001", "\u007F", "\u0085", // Cc 控制字符
            "\u3164", "\u2800", "\uFFFC"}; // 空白冒充字符

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void supplementaryAndControlPaddedOrderNoAggregatesAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String pad : PADDING) {
            fees.add(fee(pad + "OBS-1" + pad, "1.00", "USD"));
        }
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("9.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                        exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "增补平面/Cc/空白冒充归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void supplementaryAndControlPaddedCurrencyNormalizesBothSides() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-2", "10.00",
                "\uDB40\uDC01usd\u0001"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"),
                                "\u3164USD\uDB40\uDD00")),
                        exceptions::add);
        assertEquals(1, result.matched());
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pureSupplementaryOrControlCurrencyTreatedAsMissing() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-3", "10.00", "\uDB40\uDC20\u007F\u2800"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched(), "纯填充字符币种视同缺失");
        assertEquals(1, exceptions.size());
    }

    @Test
    void internalPaddingInIdentityRemovedButFreeTextSupplementaryKept()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS\\uDB40\\uDC01-4",
                 "customerCode":"CU\\u0001ST",
                 "currency":"U\\u3164SD",
                 "receiver":{"name":"A\\uD83D\\uDE00B"},
                 "items":[{"sku":"SK\\uDB40\\uDD00U","qty":1,
                           "productName":"Cafe\\u0301 \\uFFFCx"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "身份字段内部增补平面 Cf 去除");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode(), "身份字段内部 Cc 去除");
        assertEquals("USD", cmd.declaredCurrency(),
                "身份字段内部空白冒充字符去除");
        assertEquals("SKU", cmd.lines().get(0).externalSku(),
                "身份字段内部增补 Mn 变体选择符去除");
        assertEquals("A\uD83D\uDE00B", cmd.recipientName(),
                "自由文本内部合法增补平面字符保留");
        assertEquals("Cafe\u0301 \uFFFCx", cmd.lines().get(0).declaredName(),
                "自由文本内部组合记号与对象替换符保留");
    }

    @Test
    void purePaddingOrderNoRejectedAtMapping() throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree(
                "{\"outboundOrderNo\":\"\\uDB40\\uDC01\\u0001\\u3164\","
                        + "\"items\":[]}");
        assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> LingxingOmsClient.mapOrder(node),
                "纯填充字符单号视同缺失明示拒绝");
    }
}
