// 文件说明：深挖一百轮回归测试，验证 QA189 缺陷 D-189-01 修复——
// 斜线/反斜线/竖线变体族（⧶⧷╱⧺⧻⧹ 与双竖线 ‖❘❙❚∣∥⎸⎹）
// 单独作分隔符保留原样，与同族 ⧸⧵╲⁄∕¦ 已归一 '-' 口径不一致、
// 变体写法拆单；裁定变体族补映射归一 '-'，真斜线/反斜线/竖线
// 保留原样、真双分隔符保留不折叠，身份/币种两侧同口径，
// 自由文本保留原样。
// 来源：qa/reports/QA核验报告-第189轮-深挖九十九轮黑盒.md。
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
* 深挖一百轮：QA189 缺陷 D-189-01 修复。
* 斜线/反斜线/竖线变体族归一不全——⧶ U+29F6/⧷ U+29F7/
* ╱ U+2571/⧺ U+29FA/⧻ U+29FB/⧹ U+29F9 与双竖线
* ‖ U+2016/❘ U+2758/❙ U+2759/❚ U+275A/∣ U+2223/
* ∥ U+2225/⎸ U+23B8/⎹ U+23B9 单独作分隔符保留原样，
* 而同族 ⧸ U+29F8/⧵ U+29F5/╲ U+2572/⁄ U+2044/
* ∕ U+2215 与断线 ¦ U+00A6 已归一 '-'，变体写法拆单；
* 记号贴其前后已吸收（S/P 类通则）、仅本身未归一。
* 裁定（采 QA189 建议）：变体族补映射归一 '-'，真斜线/
* 反斜线/竖线保留原样；身份/币种两侧同口径，自由文本
* 保留；真双分隔符保留不折叠。
*/
class LingxingDeep100Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
    String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
        new BigDecimal(amount), currency);
    }

    @Test
    void slashBarVariantsAggregateAsOneOrder() {
        // QA189 探针：斜线/竖线变体写法与连字符写法同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
        fee("OBS\u29F61", "1.00", "U\u29F6SD"),
        fee("OBS\u20161", "1.00", "U\u2016SD"),
        fee("OBS\u25711", "1.00", "U-SD"),
        fee("OBS-1", "1.00", "U-SD"),
        fee("OBS\u29F92", "1.00", "USD"),
        fee("OBS\u22252", "1.00", "USD"),
        fee("OBS-2", "1.00", "USD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
        "OBS-1", new LocalFee(new BigDecimal("4.00"), "U\u2758SD"),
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
    void slashBarVariantTableNormalized() {
        // QA189 探针全表：斜线/反斜线变体 + 双竖线族
        int[] variants = {
            0x29F6, 0x29F7, 0x2571, 0x29FA, 0x29FB, 0x29F9,
            0x2016, 0x2758, 0x2759, 0x275A,
            0x2223, 0x2225, 0x23B8, 0x23B9};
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
        // 同族既有归一口径对照（⧸⧵╲⁄∕¦）
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u29F81"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u29F51"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u25721"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u20441"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u22151"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u00A61"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
        .reconcile(List.of(fee("OBS\u29F69", "5.00", "USD")),
        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS-9"));
        assertFalse(exceptions.get(0).contains("\u29F6"), "异常不含原变体形");
    }

    @Test
    void genuineSlashBarKeptAndNoCollision() {
        // 真斜线/反斜线/竖线为合法单号字符保留原样，与变体归一形不互撞
        assertEquals("OBS/1", LingxingOmsClient.normalizeIdentity("OBS/1"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\\1"));
        assertEquals("OBS|1", LingxingOmsClient.normalizeIdentity("OBS|1"));
        assertNotEquals(LingxingOmsClient.normalizeIdentity("OBS/1"),
        LingxingOmsClient.normalizeIdentity("OBS\u29F61"));
        // 真双分隔符保留不折叠；双变体归一双连字符同样不折叠
        assertEquals("OBS--1", LingxingOmsClient.normalizeIdentity("OBS--1"));
        assertEquals("OBS//1", LingxingOmsClient.normalizeIdentity("OBS//1"));
        assertEquals("OBS||1", LingxingOmsClient.normalizeIdentity("OBS||1"));
        assertEquals("OBS--1",
        LingxingOmsClient.normalizeIdentity("OBS\u29F6\u29F61"));
        assertEquals("OBS--1",
        LingxingOmsClient.normalizeIdentity("OBS\u2016\u20161"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
{"outboundOrderNo":"OBS\u29F68","customerCode":"AS\u2016D","currency":"USD",
"receiver":{"name":"Avi\u29F6Li","address":"9 \u2016Main St"},
"items":[{"sku":"SKU\u22231","qty":1,"productName":"gadget\u2758x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-8", cmd.externalOrderNo(), "拉取层单号斜线变体归一");
        assertEquals("LINGXING:OBS-8", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(), "拉取层客户码双竖线归一");
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(),
        "拉取层 SKU 竖线变体归一");
        assertEquals("Avi\u29F6Li", cmd.recipientName(), "自由文本姓名保留变体原样");
        assertEquals("gadget\u2758x", cmd.lines().get(0).declaredName());
    }
}
