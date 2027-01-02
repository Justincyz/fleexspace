// 文件说明：深挖九十二轮回归测试，验证 QA181 缺陷 D-181-01 修复——
// 组合记号与既有分隔符相邻或双记号连写时多生成一个 '-' 拆单：
// 记号串贴分隔符（真分隔符/变体形/可见分隔符/空格）整串吸收、
// 双记号串只生成单个 '-'，真双分隔符与真引号保留，自由文本原样。
// 来源：qa/reports/QA核验报告-第181轮-深挖九十一轮黑盒.md。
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
 * 深挖九十二轮：QA181 缺陷 D-181-01 修复。
 * 组合记号（探针 U+05B0/U+0652）与既有分隔符相邻或双记号连写
 * 时多生成一个 '-'：OBS-\u05B01 与 OBS\u05B0-1 均→OBS--1、
 * 双记号 OBS\u05B0\u06521→OBS--1、记号贴下划线/斜线→
 * OBS-_1/OBS_-1/OBS-/1/OBS/-1、记号贴空格→OBS- 1 与 OBS -1
 * 两形、可见分隔符+记号边缘 \u16EC\u05B0OBS-1→--OBS-1
 * （反序为 -OBS-1）、尾部 OBS-1\u05B0-→OBS-1--，与单分隔符
 * 写法拆单误报。裁定口径：内部组合记号串（枚举段+通则）贴
 * 分隔符（真 - _ / \ : ; | ~ ' " ` . 、分隔符变体形、可见
 * 分隔符、空白）时整串吸收不另生成 '-'，分隔符本身保留；
 * 不贴分隔符的记号串只生成单个 '-'；真双分隔符为合法单号
 * 字符保留原样不折叠；自由文本保留原样。
 */
class LingxingDeep92Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void markAdjacentSeparatorVariantsAggregateAsOneOrder() {
        // QA181 探针：记号贴连字符/双记号连写/真单同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
                fee("OBS-\u05B01", "1.00", "\u05B0USD"),
                fee("OBS\u05B0-1", "1.00", "USD\u05B0"),
                fee("OBS\u05B0\u06521", "1.00", "USD"),
                fee("OBS\u05B0\u0652\u05B01", "1.00", "USD"),
                fee("OBS\u05B01", "1.00", "USD"),
                fee("OBS-1", "1.00", "USD"));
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
                "记号贴分隔符吸收后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp,
                "查口只收到归一后单号一次，不带双连字符");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void enumeratedMarkRunsAbsorbedByAdjacentSeparator() {
        // 枚举段全段逐个：贴连字符两侧吸收、双记号只生成单个 '-'
        int[][] ranges = {{0x0300, 0x036F}, {0x1AB0, 0x1AFF},
                {0x1DC0, 0x1DFF}, {0xFE20, 0xFE2F},
                {0x20D0, 0x20FF}, {0x0483, 0x0489},
                {0x0591, 0x05BD}, {0x064B, 0x065F},
                {0x0670, 0x0670}, {0x0E31, 0x0E3A},
                {0x1D165, 0x1D172}, {0x17B4, 0x17B5},
                {0x2CEF, 0x2CF1}, {0xA8E0, 0xA8F1},
                {0x10376, 0x1037A}, {0xFB1E, 0xFB1E}};
        for (int[] range : ranges) {
            for (int cp = range[0]; cp <= range[1]; cp++) {
                String mark = Character.toString(cp);
                assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity(
                        "OBS-" + mark + "1"),
                        "记号贴连字符后吸收 U+" + Integer.toHexString(cp));
                assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity(
                        "OBS" + mark + "-1"),
                        "记号贴连字符前吸收 U+" + Integer.toHexString(cp));
                // U+034F 组合连接符为不可见填充维持移除（D-177-01
                // 裁定），双写不生成连字符；其余双记号单个 '-'
                assertEquals(cp == 0x034F ? "OBS1" : "OBS-1",
                        LingxingOmsClient.normalizeIdentity(
                                "OBS" + mark + mark + "1"),
                        "双记号只生成单个连字符 U+"
                                + Integer.toHexString(cp));
            }
        }
        // 通则例（Mn/Mc）同口径
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS-\u093E1"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u09BE-1"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u093E\u09BE1"));
        // 记号贴真分隔符：分隔符保留、记号吸收
        assertEquals("OBS_1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0_1"));
        assertEquals("OBS_1",
                LingxingOmsClient.normalizeIdentity("OBS_\u05B01"));
        assertEquals("OBS/1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0/1"));
        assertEquals("OBS/1",
                LingxingOmsClient.normalizeIdentity("OBS/\u05B01"));
        assertEquals("OBS:1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0:1"));
        assertEquals("OBS:1",
                LingxingOmsClient.normalizeIdentity("OBS:\u05B01"));
        assertEquals("OBS'1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0'1"));
        assertEquals("OBS'1",
                LingxingOmsClient.normalizeIdentity("OBS'\u05B01"));
        // 记号贴空格两形统一为单空格形
        assertEquals("OBS 1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0 1"));
        assertEquals("OBS 1",
                LingxingOmsClient.normalizeIdentity("OBS \u05B01"));
        assertEquals("OBS 1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0\u20281"));
        // 记号贴分隔符变体形：变体归一单个 '-'、记号吸收
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFF3F1"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u2010\u05B01"));
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B0\u20101"));
        // 可见分隔符+记号边缘两序统一、尾部记号贴连字符吸收
        assertEquals("-OBS-1",
                LingxingOmsClient.normalizeIdentity("\u16EC\u05B0OBS-1"));
        assertEquals("-OBS-1",
                LingxingOmsClient.normalizeIdentity("\u05B0\u16ECOBS-1"));
        assertEquals("OBS-1-",
                LingxingOmsClient.normalizeIdentity("OBS-1\u05B0-"));
        assertEquals("OBS-1-",
                LingxingOmsClient.normalizeIdentity("OBS-1-\u05B0"));
        // 币种两侧同口径
        assertEquals("US-D", LingxingFeeReconciliationService
                .normalizeCurrency("US-\u05B0D"));
        assertEquals("US-D", LingxingFeeReconciliationService
                .normalizeCurrency("US\u05B0-D"));
        assertEquals("U-SD", LingxingFeeReconciliationService
                .normalizeCurrency("U\u05B0\u0652SD"));
    }

    @Test
    void amountDifferenceYieldsSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("9.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS-\u05B01", "1.00", "USD")),
                        no -> Optional.ofNullable(local.get(no)),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertFalse(exceptions.get(0).contains("\u05B0"),
                "异常不含原记号");
        assertFalse(exceptions.get(0).contains("OBS--1"),
                "异常不含双连字符形");
    }

    @Test
    void identityFieldsNormalizedButFreeTextKeptVerbatim()
            throws Exception {
        var mapper = new ObjectMapper();
        var node = mapper.readTree("""
                {"outboundOrderNo":"OBS-\u05B04",
                 "customerCode":"AS\u05B0\u0652D",
                 "currency":"U\u05B0-SD",
                 "receiver":{"name":"Avi-\u05B0Li",
                             "address":"123 \u05B0Main St"},
                 "items":[{"sku":"SKU_\u05B01","qty":1,
                           "productName":"gadget\u05B0\u0652x"}]}
                """);
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-4", cmd.externalOrderNo(),
                "拉取层单号记号贴连字符吸收");
        assertEquals("LINGXING:OBS-4", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(),
                "拉取层客户码双记号只生成单个连字符");
        assertEquals("SKU_1", cmd.lines().get(0).externalSku(),
                "拉取层 SKU 记号贴下划线吸收");
        assertEquals("Avi-\u05B0Li", cmd.recipientName(),
                "自由文本姓名保留记号原样");
        assertEquals("123 \u05B0Main St", cmd.recipientAddress(),
                "自由文本地址保留记号原样");
        assertEquals("gadget\u05B0\u0652x",
                cmd.lines().get(0).declaredName(),
                "自由文本品名保留双记号原样");
    }

    @Test
    void genuineDoubleSeparatorsAndQuotesKept() {
        // 真双分隔符为合法单号字符，不折叠
        assertEquals("OBS--1",
                LingxingOmsClient.normalizeIdentity("OBS--1"));
        assertEquals("OBS__1",
                LingxingOmsClient.normalizeIdentity("OBS__1"));
        assertEquals("OBS//1",
                LingxingOmsClient.normalizeIdentity("OBS//1"));
        // 内部单记号仍归一 '-'，与真单 OBS1 不互撞
        assertEquals("OBS-1",
                LingxingOmsClient.normalizeIdentity("OBS\u05B01"));
        assertEquals("OBS1",
                LingxingOmsClient.normalizeIdentity("OBS1"));
        // 真引号 '/" 与反引号 ` 保留原样
        assertEquals("OBS\"1",
                LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",
                LingxingOmsClient.normalizeIdentity("OBS`1"));
        assertEquals("OBS\"1",
                LingxingOmsClient.normalizeIdentity("OBS\"\u05B01"));
    }
}
