// 文件说明：深挖八十一轮回归测试，验证 QA170 缺陷 D-170-01 修复——
// 切罗基小写同形字与点分隔符在对照层与拉取层身份字段/币种两侧
// 映射归一，不拆单误报；自由文本保留原样。
// 来源：qa/reports/QA核验报告-第170轮-深挖八十轮黑盒.md。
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
 * 深挖八十一轮：QA170 缺陷 D-170-01 修复。
 * 切罗基小写同形字与点分隔符未归一：已映射大写 Ꮟ/Ꮎ/Ꮪ/Ꮯ/Ꭰ/Ꮋ/Ꮐ
 * 的小写形 ꮟ/ꮎ/ꮪ/ꮯ/ꭰ/ꮋ/ꮐ 未映射；点分隔符 ․/‥/…/﹒ 经 NFKC
 * 变 ./../... 未归一为 '-'。
 * 裁定口径：身份字段/币种两侧补映射——切罗基小写回拉丁字母
 * （与大写同口径，另补 Ꭺ 小写 ꭹ→A），点分隔符族归一 '-'
 * （NFKC 会分解为 '.'，须在 NFKC 前映射，‥/… 归一为单个 '-'）；
 * 自由文本保留原样。
 */
class LingxingDeep81Test {

    /** 同形字/分隔符变体后均归一为 OBS-1 的写法（QA170 探针各类）。 */
    private static final String[] OBS1_VARIANTS = {
            "ꮎBS-1", // 切罗基小写 Na U+AB8E 冒充 O
            "OBꮪ-1", // 切罗基小写 Du U+ABAA 冒充 S
            "OBS․1", // one dot leader U+2024
            "OBS‥1", // two dot leader U+2025
            "OBS…1", // ellipsis U+2026
            "OBS﹒1"}; // small form full stop U+FE52

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void cherokeeLowercaseAndDotVariantsAggregateAsOneOrder() {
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
                "切罗基小写同形字与点分隔符变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void cherokeeLowercaseTableNormalizes() {
        // 切罗基小写与大写同口径：ꮟ U+AB9F→b、ꮎ U+AB8E→O、
        // ꮪ U+ABAA→S、ꮯ U+ABAF→C、ꭰ U+AB70→D、ꮋ U+AB8B→H、
        // ꮐ U+AB90→G、ꭹ U+AB79→A（Ꭺ 小写）
        assertEquals("bOSCDHGA",
                LingxingOmsClient.normalizeIdentity("ꮟꮎꮪꮯꭰꮋꮐꭹ"));
    }

    @Test
    void dotSeparatorFamilyNormalizes() {
        // 点分隔符族全表：․ ‥ … ﹒ -> 四个 '-'（‥/… 单个 '-'）
        assertEquals("OBS----1",
                LingxingOmsClient.normalizeIdentity("OBS․‥…﹒1"));
        // 币种两侧同口径：切罗基小写同形字币种归一 USD
        assertEquals("USD",
                LingxingFeeReconciliationService.normalizeCurrency("UꮪD"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"ꮎBꮪ․4",
                 "customerCode":"ꭹSD",
                 "currency":"USD",
                 "receiver":{"name":"ꭹhn Dꮎe",
                             "address":"123․Main St"},
                 "items":[{"sku":"ꮯKU…1","qty":1,
                           "productName":"ꮎBS gadget ․"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号切罗基小写同形字+点分隔符归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("ASD", cmd.storeCode(),
                "拉取层客户码切罗基小写同形字归一");
        assertEquals("CKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 切罗基小写同形字+省略号归一");
        assertEquals("ꭹhn Dꮎe", cmd.recipientName(),
                "自由文本姓名保留切罗基小写原样");
        assertEquals("123․Main St", cmd.recipientAddress(),
                "自由文本地址保留点分隔符原样");
        assertEquals("ꮎBS gadget ․", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做同形字/分隔符映射");
    }

    @Test
    void genuineNonLatinIdentityTextNotDestroyed() {
        // 无拉丁同形字的切罗基小写字母不在映射表内，保留原样
        // （ꮸ 切罗基小写 Ye U+ABB8、ꮔ 切罗基小写 Tla U+AB94）。
        assertEquals("ꮸ-2",
                LingxingOmsClient.normalizeIdentity("ꮸ-2"));
        assertEquals("ꮔ-3",
                LingxingOmsClient.normalizeIdentity("ꮔ-3"));
        // 真句点 '.' 无分隔符语义，保留原样不误伤
        assertEquals("OBS.1",
                LingxingOmsClient.normalizeIdentity("OBS.1"));
    }
}
