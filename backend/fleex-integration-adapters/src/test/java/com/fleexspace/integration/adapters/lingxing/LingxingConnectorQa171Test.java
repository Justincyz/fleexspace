// 文件说明：QA 第171轮独立黑盒，核验深挖八十一轮 D-170-01 修复
// （切罗基小写同形字、点分隔符族归一、自由文本保留原样，
// 对照层/拉取层两侧同口径），只经公开 API。
// 来源：QA170 报告 D-170-01。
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

/** QA171：D-170-01 关闭实证（用 Deep81 未用组合交叉验证）。 */
class LingxingConnectorQa171Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void cherokeeLowercaseRestAndDotVariantsAggregateMatched() {
        // ꮟ=b ꮯ=C ꭰ=D ꮋ=H ꮐ=G ꭹ=A + 点分隔符，六写法同单
        String[] variants = {
                "ꭹꮟꮯ․1", "AꮟC‥1", "ꭹbꮯ…1",
                "Abꮯ﹒1", "ꭹꮟC․1", "Aꮟꮯ…1"};
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String v : variants) {
            fees.add(fee(v, "1.00", "USD"));
        }
        List<String> queried = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    queried.add(no);
                    return Optional.of(new LocalFee(new BigDecimal("6.00"), "USD"));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(), "切罗基小写+点分隔符归一后聚合一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty());
        assertEquals(List.of("AbC-1"), queried, "查口只收到归一单号一次");
    }

    @Test
    void cherokeeLowercaseDiffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        // ꭰ=D ꮋ=H ꮐ=G + ellipsis，金额差异
        var fees = List.of(fee("ꭰꮋꮐ…171", "10.00", "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.of(
                        new LocalFee(new BigDecimal("9.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("DHG-171"), "异常信息用归一单号");
        assertFalse(exceptions.get(0).contains("ꭰ"));
        assertFalse(exceptions.get(0).contains("…"));
    }

    @Test
    void localSideCherokeeLowercaseCurrencyAlsoNormalized() {
        List<String> exceptions = new ArrayList<>();
        // 本地侧币种 ꮪ=S、ꮯ=C 冒充
        var fees = List.of(fee("OBS-171", "10.00", "USD"),
                fee("OBS-172", "10.00", "CAD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-171", new LocalFee(new BigDecimal("10.00"), "UꮪD"),
                "OBS-172", new LocalFee(new BigDecimal("10.00"), "ꮯꭹꭰ"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)),
                        exceptions::add);
        assertEquals(2, result.matched(), "本地侧切罗基小写币种同口径归一");
        assertTrue(exceptions.isEmpty());
    }

    @Test
    void pullLayerCherokeeLowercaseIdentityFreeTextVerbatim() throws Exception {
        var node = new ObjectMapper().readTree("""
                {"outboundOrderNo":"ꭰꮋꮐ‥8",
                 "customerCode":"ꮯust﹒2",
                 "currency":"UꮪD",
                 "receiver":{"name":"ꭹnn ꮋ","address":"8…Main St"},
                 "items":[{"sku":"ꮪKU․3","qty":1,
                           "productName":"ꮎBS gadget ‥"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("DHG-8", cmd.externalOrderNo(),
                "拉取层单号切罗基小写+two dot leader 归一");
        assertEquals("LINGXING:DHG-8", cmd.businessIdentityKey());
        assertEquals("Cust-2", cmd.storeCode(),
                "拉取层客户码切罗基小写+small full stop 归一");
        assertEquals("USD", cmd.declaredCurrency(),
                "拉取层币种切罗基小写归一");
        assertEquals("SKU-3", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 切罗基小写+one dot leader 归一");
        assertEquals("ꭹnn ꮋ", cmd.recipientName(), "自由文本姓名保留原样");
        assertEquals("8…Main St", cmd.recipientAddress(),
                "自由文本地址保留 ellipsis 原样");
        assertEquals("ꮎBS gadget ‥", cmd.lines().get(0).declaredName());
    }
}
