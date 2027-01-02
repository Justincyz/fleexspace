// 文件说明：深挖九十一轮回归测试，验证 QA180 缺陷 D-180-01 修复——
// 枚举段组合记号在身份字段/币种边缘按填充去除（与 Mn/Me/Mc 通则
// 边缘口径统一，不生成首尾连字符），内部仍归一 '-'；行/段分隔符
// U+2028/U+2029 与 Ogham 空格 U+1680 内部归一普通空格（与其余
// 空白族同口径）；可见分隔符边缘、真引号与自由文本保留原样。
// 来源：qa/reports/QA核验报告-第180轮-深挖九十轮黑盒.md。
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
 * 深挖九十一轮：QA180 缺陷 D-180-01 修复。
 * 枚举段组合记号（0591/064B/0E31/17B4/FB1E 九十轮段及
 * 0300/1AB0/20D0 八十八/八十九轮段）在身份字段首/尾生成
 * -OBS-1 / OBS-1-、币种 -USD / USD-，与通则例 093E/09BE/A670
 * 边缘填充去除口径不一致，复制粘贴带边缘组合记号将拆单误报。
 * 裁定口径：枚举段组合记号与通则统一——边缘（首个/末个内容
 * 字符之外）按填充去除、内部归一 '-'，纯组合记号视同缺失；
 * 可见分隔符（卢恩标点 U+16EC/16ED、修饰声调字母
 * U+A700–A71F、双低线 U+2017）非组合记号，边缘仍归一 '-'。
 * 另行/段分隔符 U+2028/U+2029（Zl/Zp）与 Ogham 空格
 * U+1680（Zs）内部原样保留，与其余空白族（NBSP 等经 NFKC
 * 归一普通空格）不一致，一并裁定内部归一普通空格、边缘去除；
 * 自由文本内部保留原样；真引号 '/" 与反引号 ` 保留原样。
 */
class LingxingDeep91Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void edgeCombiningMarkVariantsAggregateAsOneOrder() {
        // QA180 探针：枚举段组合记号作首/尾字符 + 币种边缘记号，
        // 与内部记号写法、真单写法同单聚合 matched 不拆单。
        List<LingxingOmsClient.LingxingFee> fees = List.of(
                fee("\u0591OBS-1", "1.00", "\u0591USD"),
                fee("OBS-1\u064B", "1.00", "USD\u0591"),
                fee("\u0E31OBS-1\u17B4", "1.00", "\u0300USD\uFB1E"),
                fee("OBS\u03001", "1.00", "USD"),
                fee("\uFB1EOBS-1\u1AB0", "1.00", "USD"),
                fee("OBS-1\u20D0", "1.00", "USD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("6.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(),
                "边缘组合记号去除后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次，不带首尾连字符");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void enumeratedCombiningFamilyEdgeRemovedInternalKept() {
        // 枚举段全段（八十八至九十轮组合记号段）边缘逐个去除：
        // 0300–036F 112 + 1AB0–1AFF 80 + 1DC0–1DFF 64
        // + FE20–FE2F 16 + 20D0–20FF 48 + 0483–0489 7
        // + 0591–05BD 45 + 064B–065F 21 + 0670 1 + 0E31–0E3A 10
        // + 1D165–1D172 14 + 17B4–17B5 2 + 2CEF–2CF1 3
        // + A8E0–A8F1 18 + 10376–1037A 5 + FB1E 1 = 447
        int[][] ranges = {{0x0300, 0x036F}, {0x1AB0, 0x1AFF},
                {0x1DC0, 0x1DFF}, {0xFE20, 0xFE2F},
                {0x20D0, 0x20FF}, {0x0483, 0x0489},
                {0x0591, 0x05BD}, {0x064B, 0x065F},
                {0x0670, 0x0670}, {0x0E31, 0x0E3A},
                {0x1D165, 0x1D172}, {0x17B4, 0x17B5},
                {0x2CEF, 0x2CF1}, {0xA8E0, 0xA8F1},
                {0x10376, 0x1037A}, {0xFB1E, 0xFB1E}};
        StringBuilder all = new StringBuilder();
        for (int[] range : ranges) {
            for (int cp = range[0]; cp <= range[1]; cp++) {
                all.appendCodePoint(cp);
            }
        }
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity(
                all + "OBS-1" + all),
                "枚举段组合记号边缘全去除，不生成首尾连字符");
        assertEquals("", LingxingOmsClient.normalizeIdentity(all.toString()),
                "纯组合记号视同缺失");
        // 通则例边缘同口径（既有口径不回退）
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("\u093EOBS-1\u09BE"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("\uA670OBS-1"));
        // 内部仍归一 '-'，与真单 OBS1 不互撞
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u05911"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u0E321"));
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS1"));
        // 币种两侧边缘同口径
        assertEquals("USD", LingxingFeeReconciliationService
                .normalizeCurrency("\u0591USD\u064B"));
        assertEquals("USD", LingxingFeeReconciliationService
                .normalizeCurrency("\u093EUSD"));
    }

    @Test
    void lineParagraphOghamSpaceNormalizeToPlainSpace() {
        // U+2028/U+2029/U+1680 内部归一普通空格，与 NBSP 同口径
        assertEquals("OBS 1",
                LingxingOmsClient.normalizeIdentity("OBS\u20281"));
        assertEquals("OBS 1",
                LingxingOmsClient.normalizeIdentity("OBS\u20291"));
        assertEquals("OBS 1",
                LingxingOmsClient.normalizeIdentity("OBS\u16801"));
        assertEquals("OBS 1",
                LingxingOmsClient.normalizeIdentity("OBS\u00A01"));
        // 边缘去除（既有空白口径）
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("\u2028OBS-1\u1680"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("\u2029OBS-1\u2029"));
        // 币种两侧同口径
        assertEquals("U SD", LingxingFeeReconciliationService
                .normalizeCurrency("U\u2028SD"));
        assertEquals("U SD", LingxingFeeReconciliationService
                .normalizeCurrency("U\u1680SD"));
        assertEquals("USD", LingxingFeeReconciliationService
                .normalizeCurrency("\u2029USD\u2028"));
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"\u0591OBS-4\u064B",
                 "customerCode":"\u0E31ASD\u17B4",
                 "currency":"\uFB1EUSD",
                 "receiver":{"name":"Avi\u2028Li\u1680Na",
                             "address":"123\u2029Main St"},
                 "items":[{"sku":"\u0300SKU-1\u1AB0","qty":1,
                           "productName":"gadget\u2028x\u1680y"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号边缘组合记号去除");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("ASD", cmd.storeCode(),
                "拉取层客户码边缘泰文/高棉记号去除");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 边缘组合记号去除");
        assertEquals("Avi\u2028Li\u1680Na", cmd.recipientName(),
                "自由文本姓名保留行分隔符/Ogham 空格原样");
        assertEquals("123\u2029Main St", cmd.recipientAddress(),
                "自由文本地址保留段分隔符原样");
        assertEquals("gadget\u2028x\u1680y",
                cmd.lines().get(0).declaredName(),
                "自由文本品名保留原样，不做空白映射");
    }

    @Test
    void visibleSeparatorsAndGenuineQuotesKept() {
        // 可见分隔符非组合记号，边缘仍归一 '-'（与弯引号等同口径）
        assertEquals("-OBS-1",
                LingxingOmsClient.normalizeIdentity("\u16ECOBS-1"));
        assertEquals("OBS-1-",
                LingxingOmsClient.normalizeIdentity("OBS-1\uA700"));
        assertEquals("-OBS-1",
                LingxingOmsClient.normalizeIdentity("\u2017OBS-1"));
        // 真连字符边缘为合法单号字符，保留原样
        assertEquals("-OBS-1",
                LingxingOmsClient.normalizeIdentity("-OBS-1"));
        // 真引号 '/" 与反引号 ` 保留原样
        assertEquals("OBS'1",
                LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",
                LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",
                LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
