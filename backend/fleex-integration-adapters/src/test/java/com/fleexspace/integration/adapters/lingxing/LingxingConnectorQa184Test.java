// 文件说明：QA 第184轮黑盒核验深挖九十四轮 D-183-01 修复——
// 小分号 U+FE54、全角引号 U+FF02、小反斜线 U+FE68 贴组合记号
// 吸收、标点族纳入吸收口径保留真形，用 Deep94 未用组合交叉
// 验证（未用记号码点 05B2/064E/0302/1DC3/FE23/20D2/0487 跨段
// 混排贴三符两序、双/三记号串、标点族记号后序/夹真双标点/
// 边缘两序、币种两侧、拉取层）；真双标点保留、自由文本保留。
// 只经公开 API 黑盒验证。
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

class LingxingConnectorQa184Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void smallFormsAggregateAsOneOrder() {
        // Deep94 聚合用了 05B0 贴 FE54/FF02/FE68 两序；QA184 交叉
        // 未用码点 05B2/064E/0302/1DC3/FE23/20D2 贴三符两序与
        // 双/三记号串，三种分隔符各自聚合不拆单，币种贴记号同口径。
        String[] v = {"OBS\u05B2\uFE541", "OBS\uFE54\u064E1", "OBS\u0302\u1DC3\uFF021",
                      "OBS\uFF02\uFE23\u20D21", "OBS\u0487\uFE681", "OBS\uFE68\u05B2\u064E1",
                      "OBS;1", "OBS\"1", "OBS\\1"};
        String[] cur = {"U\u05B2\uFE54SD", "U\uFE54\u064ESD", "U\u0302\uFF02SD",
                        "U\uFF02\uFE23SD", "U\u0487\uFE68SD", "U\uFE68\u05B2SD",
                        "U;SD", "U\"SD", "U\\SD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS;1", new LocalFee(new BigDecimal("3.00"), "U;SD"),
                "OBS\"1", new LocalFee(new BigDecimal("3.00"), "U\"SD"),
                "OBS\\1", new LocalFee(new BigDecimal("3.00"), "U\\SD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(3, r.ordersCompared(), "小形贴记号吸收后只对照三单");
        assertEquals(3, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(3, look.size(), "查口每单只收归一单号一次");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void markAbsorbedByPunctuationFamilyUnusedCombos() {
        // Deep94 验标点族多为 05B0 两序全表；QA184 交叉未用码点、
        // 双/三记号串、记号夹真双标点、边缘两序、币种两侧。
        assertEquals("OBS#1", LingxingOmsClient.normalizeIdentity("OBS#\u05B21"));
        assertEquals("OBS$1", LingxingOmsClient.normalizeIdentity("OBS\uFF04\u064E1"));
        assertEquals("OBS%1", LingxingOmsClient.normalizeIdentity("OBS\u0302\uFE6A1"));
        assertEquals("OBS@1", LingxingOmsClient.normalizeIdentity("OBS\uFE6B\u1DC31"));
        assertEquals("OBS[1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u064E\uFF3B1"));
        assertEquals("OBS]1", LingxingOmsClient.normalizeIdentity("OBS\uFF3D\uFE23\u20D21"));
        assertEquals("OBS{1", LingxingOmsClient.normalizeIdentity("OBS\uFE5B\u04871"));
        assertEquals("OBS}1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\uFE5C1"));
        assertEquals("OBS!1", LingxingOmsClient.normalizeIdentity("OBS\uFE57\u064E1"));
        assertEquals("OBS?1", LingxingOmsClient.normalizeIdentity("OBS\u0302\uFE561"));
        assertEquals("OBS&1", LingxingOmsClient.normalizeIdentity("OBS\uFE60\u1DC31"));
        assertEquals("OBS*1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\uFE611"));
        assertEquals("OBS+1", LingxingOmsClient.normalizeIdentity("OBS\uFE62\uFE231"));
        assertEquals("OBS<1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\uFE641"));
        assertEquals("OBS>1", LingxingOmsClient.normalizeIdentity("OBS\uFE65\u20D21"));
        assertEquals("OBS=1", LingxingOmsClient.normalizeIdentity("OBS\u0487\uFE661"));
        assertEquals("OBS^1", LingxingOmsClient.normalizeIdentity("OBS\uFF3E\u05B21"));
        assertEquals("OBS(1", LingxingOmsClient.normalizeIdentity("OBS\uFE59\u064E1"));
        assertEquals("OBS)1", LingxingOmsClient.normalizeIdentity("OBS\u0302\uFE5A1"));
        // 记号夹在真双标点之间：双标点保留、记号吸收
        assertEquals("OBS##1", LingxingOmsClient.normalizeIdentity("OBS#\u05B2#1"));
        assertEquals("OBS;#1", LingxingOmsClient.normalizeIdentity("OBS\uFE54\u064E#1"));
        assertEquals("OBS#;1", LingxingOmsClient.normalizeIdentity("OBS#\u0302\uFE541"));
        // 边缘记号贴小形/标点两序统一，尾部同口径
        assertEquals(";OBS;1", LingxingOmsClient.normalizeIdentity("\u05B2\uFE54OBS;1"));
        assertEquals("#OBS#1", LingxingOmsClient.normalizeIdentity("\uFF03\u064EOBS#1"));
        assertEquals("OBS;1;", LingxingOmsClient.normalizeIdentity("OBS;1\uFE54\u1DC3"));
        assertEquals("OBS#1#", LingxingOmsClient.normalizeIdentity("OBS#1#\uFE23"));
        // 币种两侧标点族/小形双记号同口径
        assertEquals("U#SD", LingxingFeeReconciliationService.normalizeCurrency("U#\u05B2\u064ESD"));
        assertEquals("U;SD", LingxingFeeReconciliationService.normalizeCurrency("U\u0302\u1DC3\uFE54SD"));
        assertEquals("U\"SD", LingxingFeeReconciliationService.normalizeCurrency("U\uFF02\uFE23SD"));
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B2\uFE689", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS\\9"));
        assertFalse(ex.get(0).contains("\u05B2"), "异常不含原组合记号");
        assertFalse(ex.get(0).contains("OBS-\\9"), "异常不含多连字符形");
    }

    @Test void genuinePunctuationKeptAndNoCollision() {
        // 真双标点/混合连写保留不折叠（交叉 Deep94 未用组合）
        assertEquals("OBS##1", LingxingOmsClient.normalizeIdentity("OBS##1"));
        assertEquals("OBS#;1", LingxingOmsClient.normalizeIdentity("OBS#;1"));
        assertEquals("OBS;;1", LingxingOmsClient.normalizeIdentity("OBS;;1"));
        assertEquals("OBS\"\"1", LingxingOmsClient.normalizeIdentity("OBS\"\"1"));
        assertEquals("OBS\\\\1", LingxingOmsClient.normalizeIdentity("OBS\\\\1"));
        // 小形单独归一真形，与真单 OBS1/真分号单不互撞
        assertEquals("OBS;1", LingxingOmsClient.normalizeIdentity("OBS\uFE541"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
        // 全角字母/数字为内容字符：记号贴其前仍生成单个 '-'
        assertEquals("OBS-A1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\uFF211"));
        assertEquals("OBS-11", LingxingOmsClient.normalizeIdentity("OBS\u064E\uFF111"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\uFE54\u05B28","customerCode":"AS\uFF03\u064ED","currency":"U\u05B2\uFE54SD",
           "receiver":{"name":"Avi\uFE54\u05B2Li","address":"9 \uFF02Main St"},
           "items":[{"sku":"SKU\uFE68\u03021","qty":1,"productName":"gadget\uFE68\u05B2x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS;8", cmd.externalOrderNo(), "拉取层单号小分号贴记号吸收");
        assertEquals("LINGXING:OBS;8", cmd.businessIdentityKey());
        assertEquals("AS#D", cmd.storeCode(), "拉取层客户码全角井号贴记号吸收、井号保留");
        assertEquals("SKU\\1", cmd.lines().get(0).externalSku(), "拉取层 SKU 小反斜线贴记号吸收");
        assertEquals("Avi\uFE54\u05B2Li", cmd.recipientName(), "自由文本姓名保留小分号/记号原样");
        assertEquals("9 \uFF02Main St", cmd.recipientAddress());
        assertEquals("gadget\uFE68\u05B2x", cmd.lines().get(0).declaredName());
    }
}
