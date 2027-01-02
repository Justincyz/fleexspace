// 文件说明：深挖七十五轮回归测试，验证 QA164 缺陷 D-164-01 修复——
// 未分配（Cn）、私用（Co）、替换符 U+FFFD 与组合记号 Me/Mc 族填充
// 在对照层与拉取层两侧同口径归一，不拆单误报；Me/Mc 身份字段内部
// 去除、自由文本内部保留（合法组合记号语义）。
// 来源：qa/reports/QA核验报告-第164轮-深挖七十四轮黑盒.md。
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
 * 深挖七十五轮：QA164 缺陷 D-164-01 修复。
 * 未分配 Cn（U+0378/U+2065）、私用 Co（U+E000/U+F8FF 图标字体复制
 * 常见、增补私用 U+F0000）、替换符 U+FFFD（编码损坏残留）、围合
 * 记号 Me（U+A670；原 U+20DD 已于深挖八十九轮 D-178-01 改归一分隔符）、间距记号 Mc（U+093E）须同口径归一：对照层
 * 单号/币种两侧、拉取层一致，同单不得拆单误报；纯填充视同缺失。
 * 裁定口径：Cn/Co/U+FFFD 进不可见填充族（边缘与身份内部均去除）；
 * Me/Mc 与 Mn 同口径——身份字段内部去除，自由文本内部保留合法
 * 组合记号语义、仅去边缘填充。
 */
class LingxingDeep75Test {

    /** QA164 探针 7 类填充字符 + 增补平面私用 U+F0000。 */
    private static final String[] PADDING = {
            "\u0378", "\u2065", // Cn 未分配
            "\uE000", "\uF8FF", // Co 私用（图标字体）
            "\uDB80\uDC00", // U+F0000 增补私用 Co
            "\uFFFD", // 替换符
            "\uA670", // Me 围合记号（边缘填充去除；内部见 D-179-01 通则归一 '-'）
            "\u093E"}; // Mc 间距记号

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void cnCoReplacementAndMarkPaddedOrderNoAggregatesAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String pad : PADDING) {
            fees.add(fee(pad + "OBS-1" + pad, "1.00", "USD"));
        }
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("8.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                        exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "Cn/Co/U+FFFD/Me/Mc 归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void cnCoReplacementAndMarkPaddedCurrencyNormalizesBothSides() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-2", "10.00", "\uE000usd\uFFFD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"),
                                "\u0378USD\uA670")),
                        exceptions::add);
        assertEquals(1, result.matched());
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pureCnCoReplacementOrMarkCurrencyTreatedAsMissing() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee("OBS-3", "10.00", "\uE000\uFFFD\u093E"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("10.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched(), "纯填充字符币种视同缺失");
        assertEquals(1, exceptions.size());
    }

    @Test
    void internalPaddingInIdentityRemovedButFreeTextMarksKept()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS\\uE000-4",
                 "customerCode":"CU\\uFFFDST",
                 "currency":"U\\uA670SD",
                 "receiver":{"name":"\\u0915\\u093E\\u092E"},
                 "items":[{"sku":"SK\\u0378U","qty":1,
                           "productName":"A\\u20DDB \\uE000x"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "身份字段内部 Co 私用字符去除");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("CUST", cmd.storeCode(), "身份字段内部 U+FFFD 去除");
        assertEquals("U-SD", cmd.declaredCurrency(),
                "身份字段内部 Me 围合记号归一 '-'（D-179-01 通则，"
                        + "原移除口径改分隔符口径）");
        assertEquals("SKU", cmd.lines().get(0).externalSku(),
                "身份字段内部 Cn 未分配字符去除");
        assertEquals("\u0915\u093E\u092E", cmd.recipientName(),
                "自由文本内部 Mc 间距记号保留合法语义");
        assertEquals("A\u20DDB \uE000x", cmd.lines().get(0).declaredName(),
                "自由文本内部 Me/Co 保留，仅去边缘填充");
    }

    @Test
    void purePaddingOrderNoRejectedAtMapping() throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree(
                "{\"outboundOrderNo\":\"\\uE000\\uFFFD\\uA670\","
                        + "\"items\":[]}");
        assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> LingxingOmsClient.mapOrder(node),
                "纯填充字符单号视同缺失明示拒绝");
    }
}
