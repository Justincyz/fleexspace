// 文件说明：深挖八十八轮回归测试，验证 QA177 缺陷 D-177-01 修复——
// 组合附加符号与 IPA 喉塞类等作分隔符在对照层与拉取层身份字段/
// 币种两侧归一 '-'，不拆单误报、不与真单互撞；真引号与自由
// 文本保留原样。
// 来源：qa/reports/QA核验报告-第177轮-深挖八十七轮黑盒.md。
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
 * 深挖八十八轮：QA177 缺陷 D-177-01 修复。
 * 组合附加符号（U+0300–036F）作分隔符归一不一致——部分被
 * 不可见格式字符口径移除（OBS\u03001→OBS1，与真单 OBS1
 * 互撞）、部分经 NFKC 与前字组合成 Ś/Ŝ/Ṡ/Ş 形拆单；
 * IPA 喉塞类 ʔʕʠʡʢ（U+0294/0295/02A0–02A2）、᛫（U+16EB
 * 卢恩单点）、‗（U+2017 双低线，NFKC 分解为空格+组合双
 * 低线）作分隔符未归一 '-'（音标/拼音复制粘贴为真实场景）。
 * 裁定口径：身份字段/币种两侧组合附加符号族在 NFKC 组合/
 * 移除前归一单个 '-'，IPA 喉塞类/卢恩单点归一 '-'，双低线
 * 须在 NFKC 前归一单个 '-' 不生成空格；U+034F 组合连接符
 * 为不可见填充字符，维持移除口径（D-162-01）不作分隔符；
 * 真引号 '/" 与反引号 ` 为合法单号字符保留原样；自由文本
 * （含 Cafe\u0301 类组合重音姓名/品名）保留原样。
 */
class LingxingDeep88Test {

    /** 组合符号/IPA/卢恩/双低线变体后均归一为 OBS-1 的写法
     *  （QA177 探针各类），共 18 类。 */
    private static final String[] OBS1_VARIANTS = {
            "OBS\u03001", // combining grave accent（原被移除互撞）
            "OBS\u03011", // combining acute accent（原组合成 Ś）
            "OBS\u03021", // combining circumflex accent（Ŝ）
            "OBS\u03031", // combining tilde
            "OBS\u03041", // combining macron
            "OBS\u03071", // combining dot above（Ṡ）
            "OBS\u03081", // combining diaeresis
            "OBS\u03231", // combining dot below
            "OBS\u03271", // combining cedilla（Ş）
            "OBS\u03331", // combining double low line
            "OBS\u036F1", // combining latin small letter x
            "OBS\u02941", // latin letter glottal stop ʔ
            "OBS\u02951", // latin letter pharyngeal voiced fricative ʕ
            "OBS\u02A01", // latin small letter q with hook ʠ
            "OBS\u02A11", // latin letter glottal stop with stroke ʡ
            "OBS\u02A21", // latin letter reversed glottal stop with stroke ʢ
            "OBS\u16EB1", // runic single punctuation ᛫
            "OBS\u20171"}; // double low line ‗（NFKC 分解为空格+组合符）

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void combiningMarkVariantsAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (String variant : OBS1_VARIANTS) {
            fees.add(fee(variant, "1.00", "USD"));
        }
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("18.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "组合符号变体归一后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void combiningMarkFamilyNormalizes() {
        // 组合附加符号全表 U+0300–036F 共 112 个，其中 U+034F
        // 组合连接符为不可见填充维持移除，其余 111 个 -> '-'
        StringBuilder all = new StringBuilder("OBS");
        for (int cp = 0x0300; cp <= 0x036F; cp++) {
            all.appendCodePoint(cp);
        }
        all.append('1');
        // 深挖九十二轮 D-181-01：整段连写为一记号串，只生成
        // 单个 '-'（逐个内部归一见 Deep92 全段断言）
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity(all.toString()));
        // U+034F 组合连接符不可见填充口径不变（D-162-01）
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS\u034F1"));
    }

    @Test
    void combiningMarksNormalizeBeforeCompositionOrRemoval() {
        // 原被移除与真单互撞：OBS\u03001 不得归一为 OBS1
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u03001"));
        // 原 NFKC 组合成 Ś/Ŝ/Ṡ/Ş 拆单：须组合前归一 '-'
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u03011"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u03021"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u03071"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u03271"));
        // 双低线 ‗ NFKC 分解为空格+组合符，须 NFKC 前归一 '-'
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u20171"));
        // 真单 OBS1 本身为合法单号，保留原样与变体形不互撞
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS1"));
        // 币种两侧同口径：组合符号/IPA 喉塞币种归一
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\u0301D"));
        assertEquals("U-D",
                LingxingFeeReconciliationService.normalizeCurrency(
                        "U\u0294D"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS\u03014",
                 "customerCode":"AS\u0294D",
                 "currency":"USD",
                 "receiver":{"name":"Cafe\u0301 Li\u030C Na",
                             "address":"123 \u2017Main\u16EB St"},
                 "items":[{"sku":"SKU\u16EB1","qty":1,
                           "productName":"gadget\u0301 \u0294x\u02A2"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号组合重音归一");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(),
                "拉取层客户码 IPA 喉塞归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 卢恩单点归一单个连字符");
        assertEquals("Cafe\u0301 Li\u030C Na", cmd.recipientName(),
                "自由文本姓名保留组合重音原样");
        assertEquals("123 \u2017Main\u16EB St", cmd.recipientAddress(),
                "自由文本地址保留双低线/卢恩单点原样");
        assertEquals("gadget\u0301 \u0294x\u02A2",
                cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做组合符号映射");
    }

    @Test
    void genuineQuotesNotDestroyed() {
        // 真引号 '/" 与反引号 ` 为合法单号字符，保留原样
        // （组合符号变体已归一，不与真形混淆）。
        assertEquals("OBS'1",
                LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",
                LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",
                LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
