// 文件说明：深挖七十九轮回归测试，验证 QA168 缺陷 D-168-01 修复——
// 科普特/亚美尼亚/切罗基其余同形字与分隔符变体（斜杠/中点/
// 长破折号族）在对照层与拉取层身份字段/币种两侧映射归一，
// 不拆单误报；自由文本保留原样。
// 来源：qa/reports/QA核验报告-第168轮-深挖七十八轮黑盒.md。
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
 * 深挖七十九轮：QA168 缺陷 D-168-01 修复。
 * 其余文字系统同形字与分隔符变体未归一：科普特 ⲀⲂⲈⲎⲒⲠⲢⲤⲦⲨⲪⲬ、
 * 亚美尼亚 Ս/Տ/ո、切罗基 Ꭺ/Ꭰ/Ꮋ/Ꮐ 冒充拉丁字母；分隔符变体
 * ⁄/∕/·/‧/・/⸺/⸻ 未归一。裁定口径：身份字段/币种两侧补映射——
 * 同形字回拉丁字母（科普特 Fi Ⲫ/ⲫ 无拉丁同形，归一希腊 Φ/φ），
 * 分隔符族归一 '-'；自由文本保留原样。
 */
class LingxingDeep79Test {

    /** 同形字/分隔符变体后均归一为 OBS-1 的写法（QA168 探针各类）。 */
    private static final String[] OBS1_VARIANTS = {
            "ⲞBS-1", // 科普特 O（七十八轮已映射，交叉锚点）
            "OⲂS-1", // 科普特 Vida U+2C82 冒充 B
            "OBՏ-1", // 亚美尼亚 Tiwn U+054F 冒充 S
            "OBS⁄1", // fraction slash U+2044
            "OBS∕1", // division slash U+2215
            "OBS·1", // middle dot U+00B7
            "OBS‧1", // hyphenation point U+2027
            "OBS・1", // 片假名中点 U+30FB
            "OBS⸺1", // two-em dash U+2E3A
            "OBS⸻1"}; // three-em dash U+2E3B

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void copticAndSeparatorVariantsAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("10.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "科普特同形字与分隔符变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void copticTableNormalizes() {
        // 科普特大写同形字全表（QA168 探针）：ⲀⲂⲈⲎⲒⲠⲢⲤⲦⲨⲪⲬ
        // -> ABEHIP P CTYΦX（Ⲡ Pi 与 Ⲣ Ro 均形似 P，Ⲫ Fi 无拉丁
        // 同形归一希腊 Φ）
        assertEquals("ABE HIPPCTYΦX".replace(" ", ""),
                LingxingOmsClient.normalizeIdentity("ⲀⲂⲈⲎⲒⲠⲢⲤⲦⲨⲪⲬ"));
        // 科普特小写同形字：ⲁⲃⲉⲏⲓⲡⲣⲥⲧⲩⲫⲭ -> abehippctyφx
        assertEquals("abehippctyφx",
                LingxingOmsClient.normalizeIdentity("ⲁⲃⲉⲏⲓⲡⲣⲥⲧⲩⲫⲭ"));
    }

    @Test
    void armenianCherokeeAndSeparatorFamilyNormalize() {
        // 亚美尼亚：Ս U+054D 形似 U、Տ U+054F 形似 S、ո U+0578 形似 n
        assertEquals("USn",
                LingxingOmsClient.normalizeIdentity("ՍՏո"));
        // 切罗基：Ꭺ U+13AA 形似 A、Ꭰ U+13A0 形似 D、
        // Ꮋ U+13BB 形似 H、Ꮐ U+13C0 形似 G（Unicode confusables）
        assertEquals("ADHG",
                LingxingOmsClient.normalizeIdentity("ᎪᎠᎻᏀ"));
        // 分隔符族全表：⁄ ∕ · ‧ ・ ⸺ ⸻ -> 七个 '-'
        assertEquals("OBS-------1",
                LingxingOmsClient.normalizeIdentity("OBS⁄∕·‧・⸺⸻1"));
        assertEquals("USD",
                LingxingFeeReconciliationService.normalizeCurrency("USD"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"ⲞBՏ・4",
                 "customerCode":"ՍSD",
                 "currency":"USD",
                 "receiver":{"name":"Սhn Dոe",
                             "address":"123・Main St"},
                 "items":[{"sku":"ᎪKU⁄1","qty":1,
                           "productName":"ⲀBS gadget ·"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号科普特/亚美尼亚同形字+片假名中点归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("USD", cmd.storeCode(),
                "拉取层客户码亚美尼亚同形字归一");
        assertEquals("AKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 切罗基同形字+斜杠归一");
        assertEquals("Սhn Dոe", cmd.recipientName(),
                "自由文本姓名保留亚美尼亚原样");
        assertEquals("123・Main St", cmd.recipientAddress(),
                "自由文本地址保留片假名中点原样");
        assertEquals("ⲀBS gadget ·", cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做同形字/分隔符映射");
    }

    @Test
    void genuineNonLatinIdentityTextNotDestroyed() {
        // 无拉丁同形字的科普特/亚美尼亚/切罗基字母不在映射表内，
        // 保留原样（ⲰⲪ 中 Ⲫ 已归一 Φ，故用 Ⲱ 与亚美尼亚 ԺԼ）。
        assertEquals("ԺԼ-2",
                LingxingOmsClient.normalizeIdentity("ԺԼ-2"));
        assertEquals("Ⲱ-3",
                LingxingOmsClient.normalizeIdentity("Ⲱ-3"));
    }
}
