// 文件说明：深挖一百零一轮回归测试，验证 QA190 缺陷 D-190-01 修复——
// 斜线/竖线同族残余变体（⫽⫻∤∦⏐⎮ǀǁǂ╳）单独作分隔符保留原样，
// 与同族 ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹ 及 ⧸⧵╲⁄∕¦ 已归一 '-' 口径不一致、
// 变体写法拆单；裁定残余变体族补映射归一 '-'，真斜线/反斜线/竖线
// 保留原样、真双分隔符保留不折叠，身份/币种两侧同口径，
// 自由文本保留原样。
// 来源：qa/reports/QA核验报告-第190轮-深挖一百轮黑盒.md。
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
* 深挖一百零一轮：QA190 缺陷 D-190-01 修复。
* 斜线/竖线同族残余变体归一不全——⫽ U+2AFD（double
* solidus）/⫻ U+2AFB（triple solidus）/∤ U+2224（not
* divide）/∦ U+2226（not parallel）/⏐ U+23D0（vertical
* line extension）/⎮ U+23AE（integral extension）/
* ǀ U+01C0/ǁ U+01C1/ǂ U+01C2（click 字母，形似竖线）/
* ╳ U+2573（box drawings X）单独作分隔符保留原样，
* 而同族 ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹ 与 ⧸⧵╲⁄∕¦ 已归一
* '-'，变体写法拆单。
* 裁定（采 QA190 建议）：残余变体族补映射归一 '-'，真
* 斜线/反斜线/竖线保留原样；身份/币种两侧同口径，
* 自由文本保留；真双分隔符保留不折叠。
*/
class LingxingDeep101Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
    String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
        new BigDecimal(amount), currency);
    }

    @Test
    void residualSlashBarVariantsAggregateAsOneOrder() {
        // QA190 探针：残余变体写法与连字符写法同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
        fee("OBS\u2AFD1", "1.00", "U\u2AFDSD"),
        fee("OBS\u22261", "1.00", "U\u2226SD"),
        fee("OBS\u01C01", "1.00", "U-SD"),
        fee("OBS-1", "1.00", "U-SD"),
        fee("OBS\u25732", "1.00", "USD"),
        fee("OBS\u23D02", "1.00", "USD"),
        fee("OBS-2", "1.00", "USD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
        "OBS-1", new LocalFee(new BigDecimal("4.00"), "U\u01C1SD"),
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
        // QA190 探针全表：残余斜线/竖线变体十类
        int[] variants = {
            0x2AFD, 0x2AFB, 0x2224, 0x2226, 0x23D0,
            0x23AE, 0x01C0, 0x01C1, 0x01C2, 0x2573};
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
        // 同族既有归一口径对照（⧶‖ 与 ⧸¦）
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u29F61"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u20161"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u29F81"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u00A61"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
        .reconcile(List.of(fee("OBS\u2AFD9", "5.00", "USD")),
        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS-9"));
        assertFalse(exceptions.get(0).contains("\u2AFD"), "异常不含原变体形");
    }

    @Test
    void genuineSlashBarKeptAndNoCollision() {
        // 真斜线/反斜线/竖线为合法单号字符保留原样，与变体归一形不互撞
        assertEquals("OBS/1", LingxingOmsClient.normalizeIdentity("OBS/1"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\\1"));
        assertEquals("OBS|1", LingxingOmsClient.normalizeIdentity("OBS|1"));
        assertNotEquals(LingxingOmsClient.normalizeIdentity("OBS/1"),
        LingxingOmsClient.normalizeIdentity("OBS\u2AFD1"));
        assertNotEquals(LingxingOmsClient.normalizeIdentity("OBS|1"),
        LingxingOmsClient.normalizeIdentity("OBS\u01C01"));
        // 真双分隔符保留不折叠；双变体归一双连字符同样不折叠
        assertEquals("OBS--1", LingxingOmsClient.normalizeIdentity("OBS--1"));
        assertEquals("OBS//1", LingxingOmsClient.normalizeIdentity("OBS//1"));
        assertEquals("OBS||1", LingxingOmsClient.normalizeIdentity("OBS||1"));
        assertEquals("OBS--1",
        LingxingOmsClient.normalizeIdentity("OBS\u2AFD\u2AFD1"));
        assertEquals("OBS--1",
        LingxingOmsClient.normalizeIdentity("OBS\u01C0\u01C11"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
{"outboundOrderNo":"OBS\u2AFD8","customerCode":"AS\u2226D","currency":"USD",
"receiver":{"name":"Avi\u2AFDLi","address":"9 \u2226Main St"},
"items":[{"sku":"SKU\u01C21","qty":1,"productName":"gadget\u2573x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-8", cmd.externalOrderNo(), "拉取层单号残余变体归一");
        assertEquals("LINGXING:OBS-8", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(), "拉取层客户码残余变体归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
        "拉取层 SKU 残余变体归一");
        assertEquals("Avi\u2AFDLi", cmd.recipientName(), "自由文本姓名保留变体原样");
        assertEquals("gadget\u2573x", cmd.lines().get(0).declaredName());
    }
}
