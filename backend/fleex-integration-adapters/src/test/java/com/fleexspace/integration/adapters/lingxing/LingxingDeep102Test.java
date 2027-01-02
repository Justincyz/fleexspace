// 文件说明：深挖一百零二轮回归测试，验证 QA191 缺陷 D-191-01 修复——
// 斜线/竖线同族残余变体（ǃ⫼⫴⦀⫾⫿⎪⦙⦚⟋⟍）单独作分隔符保留原样，
// 与同族 ⫽⫻∤∦⏐⎮ǀǁǂ╳ 及 ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹、⧸⧵╲⁄∕¦ 已归一 '-'
// 口径不一致、变体写法拆单；裁定残余变体族补映射归一 '-'，
// 真斜线/反斜线/竖线保留原样、真双分隔符保留不折叠，
// 身份/币种两侧同口径，自由文本保留原样。
// 来源：qa/reports/QA核验报告-第191轮-深挖一百零一轮黑盒.md。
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
* 深挖一百零二轮：QA191 缺陷 D-191-01 修复。
* 斜线/竖线同族残余变体归一不全——ǃ U+01C3（retroflex
* click，ǀǁǂ 同族）/⫼ U+2AFC（large triple vertical
* bar）/⫴ U+2AF4（triple vertical bar relation）/
* ⦀ U+2980（triple vertical bar delimiter）/⫾ U+2AFE
* （white vertical bar）/⫿ U+2AFF（n-ary white vertical
* bar）/⎪ U+23AA（curly bracket extension，⎮ 同族）/
* ⦙ U+2999（dotted fence）/⦚ U+299A（vertical zigzag
* line）/⟋ U+27CB（rising diagonal）/⟍ U+27CD（falling
* diagonal）单独作分隔符保留原样，而同族
* ⫽⫻∤∦⏐⎮ǀǁǂ╳ 与 ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹ 及 ⧸⧵╲⁄∕¦
* 已归一 '-'，变体写法拆单。
* 裁定（采 QA191 建议）：残余变体族补映射归一 '-'，真
* 斜线/反斜线/竖线保留原样；身份/币种两侧同口径，
* 自由文本保留；真双分隔符保留不折叠。
*/
class LingxingDeep102Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
    String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
        new BigDecimal(amount), currency);
    }

    @Test
    void residualSlashBarVariantsAggregateAsOneOrder() {
        // QA191 探针：残余变体写法与连字符写法同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
        fee("OBS\u01C31", "1.00", "U\u01C3SD"),
        fee("OBS\u2AFC1", "1.00", "U\u2AFCSD"),
        fee("OBS\u27CB1", "1.00", "U-SD"),
        fee("OBS-1", "1.00", "U-SD"),
        fee("OBS\u299A2", "1.00", "USD"),
        fee("OBS\u23AA2", "1.00", "USD"),
        fee("OBS-2", "1.00", "USD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
        "OBS-1", new LocalFee(new BigDecimal("4.00"), "U\u2980SD"),
        "OBS-2", new LocalFee(new BigDecimal("3.00"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
        .reconcile(fees, no -> {
            lookedUp.add(no);
            return Optional.ofNullable(local.get(no));
        }, exceptions::add);
        assertEquals(2, result.ordersCompared(), "变体归一后只对照两单");
        assertEquals(2, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(2, lookedUp.size(), "查口每单只收归一单号一次");
        assertTrue(lookedUp.contains("OBS-1") && lookedUp.contains("OBS-2"));
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void residualSlashBarVariantTableNormalized() {
        // QA191 探针全表：残余斜线/竖线变体十一类
        int[] variants = {
            0x01C3, 0x2AFC, 0x2AF4, 0x2980, 0x2AFE, 0x2AFF,
            0x23AA, 0x2999, 0x299A, 0x27CB, 0x27CD};
        for (int cp : variants) {
            String v = new String(Character.toChars(cp));
            String tag = "U+" + Integer.toHexString(cp);
            assertEquals("OBS-1",
            LingxingOmsClient.normalizeIdentity("OBS" + v + "1"),
            "变体 " + tag + " 归一 '-'");
            // 记号贴变体前后吸收，只生成单个 '-' 不生成双连字符
            assertEquals("OBS-1",
            LingxingOmsClient.normalizeIdentity("OBS\u05B5" + v + "1"),
            "记号+变体 " + tag + " 吸收");
            assertEquals("OBS-1",
            LingxingOmsClient.normalizeIdentity("OBS" + v + "\u05B51"),
            "变体 " + tag + "+记号 吸收");
            // 币种两侧对称
            assertEquals("U-SD",
            LingxingFeeReconciliationService.normalizeCurrency("U" + v + "SD"),
            "币种变体 " + tag + " 归一 '-'");
        }
        // 同族既有归一口径对照（⫽ǀ 与 ⧶‖、⧸¦）
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u2AFD1"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u01C01"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u29F61"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u20161"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u29F81"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u00A61"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
        .reconcile(List.of(fee("OBS\u01C39", "5.00", "USD")),
        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS-9"));
        assertFalse(exceptions.get(0).contains("\u01C3"), "异常不含原变体形");
    }

    @Test
    void genuineSlashBarKeptAndNoCollision() {
        // 真斜线/反斜线/竖线为合法单号字符保留原样，与变体归一形不互撞
        assertEquals("OBS/1", LingxingOmsClient.normalizeIdentity("OBS/1"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\\1"));
        assertEquals("OBS|1", LingxingOmsClient.normalizeIdentity("OBS|1"));
        assertNotEquals(LingxingOmsClient.normalizeIdentity("OBS/1"),
        LingxingOmsClient.normalizeIdentity("OBS\u27CB1"));
        assertNotEquals(LingxingOmsClient.normalizeIdentity("OBS|1"),
        LingxingOmsClient.normalizeIdentity("OBS\u01C31"));
        // 真双分隔符保留不折叠；双变体归一双连字符同样不折叠
        assertEquals("OBS--1", LingxingOmsClient.normalizeIdentity("OBS--1"));
        assertEquals("OBS//1", LingxingOmsClient.normalizeIdentity("OBS//1"));
        assertEquals("OBS||1", LingxingOmsClient.normalizeIdentity("OBS||1"));
        assertEquals("OBS--1",
        LingxingOmsClient.normalizeIdentity("OBS\u01C3\u01C31"));
        assertEquals("OBS--1",
        LingxingOmsClient.normalizeIdentity("OBS\u2AFC\u29801"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
{"outboundOrderNo":"OBS\u01C38","customerCode":"AS\u27CDD","currency":"USD",
"receiver":{"name":"Avi\u01C3Li","address":"9 \u27CDMain St"},
"items":[{"sku":"SKU\u29991","qty":1,"productName":"gadget\u299Ax"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-8", cmd.externalOrderNo(), "拉取层单号残余变体归一");
        assertEquals("LINGXING:OBS-8", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(), "拉取层客户码残余变体归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
        "拉取层 SKU 残余变体归一");
        assertEquals("Avi\u01C3Li", cmd.recipientName(), "自由文本姓名保留变体原样");
        assertEquals("gadget\u299Ax", cmd.lines().get(0).declaredName());
    }
}
