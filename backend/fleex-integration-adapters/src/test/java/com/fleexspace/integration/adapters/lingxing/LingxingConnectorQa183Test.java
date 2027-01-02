// 文件说明：QA 第183轮黑盒核验深挖九十三轮 D-182-01 修复——
// 中点变体 U+FF65/U+0387 与小连字符 U+FE63 贴组合记号吸收、
// 逗号族纳入吸收口径保留真形，用 Deep93 未用组合交叉验证
// （未用记号码点 05B2/064E/0302/1DC3/FE23/20D2/0487 跨段混排
// 贴中点变体/逗号族两序、双/三记号串、记号夹真双逗号、边缘
// 两序、币种两侧、拉取层）；真双逗号保留、自由文本保留原样。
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

class LingxingConnectorQa183Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void middleDotVariantsAggregateAsOneOrder() {
        // Deep93 聚合用了 05B0 贴 FF65/0387 两序；QA183 交叉未用码点
        // 05B2/064E/0302/1DC3/FE23/20D2 贴 FF65/0387/FE63 两序与
        // 双/三记号串，与真单同单聚合，币种贴记号同口径。
        String[] v = {"OBS\u05B2\uFF651", "OBS\u0387\u064E1", "OBS\u0302\u1DC3\uFE631",
                      "OBS\uFE63\uFE23\u20D21", "OBS\uFF651", "OBS-1"};
        String[] cur = {"U\u05B2\uFF65SD", "U\u0387\u064ESD", "U\uFE63SD", "U-SD", "U\uFF65SD", "U-SD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("6.00"), "U-SD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(1, r.ordersCompared(), "中点变体贴记号吸收后只对照一单");
        assertEquals(1, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(List.of("OBS-1"), look, "查口只收归一单号一次，不带双连字符");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void markAbsorbedByCommaFamilyUnusedCombos() {
        // Deep93 验逗号族多为记号在前序；QA183 交叉记号在后序与
        // 未用码点、双记号串、记号夹真双逗号、边缘两序。
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS,\u05B21"));
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS\uFF0C\u064E1"));
        assertEquals("OBS\u30011", LingxingOmsClient.normalizeIdentity("OBS\uFF64\u03021"));
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS\uFE50\u1DC31"));
        assertEquals("OBS\u30011", LingxingOmsClient.normalizeIdentity("OBS\uFE51\uFE231"));
        assertEquals("OBS\u30021", LingxingOmsClient.normalizeIdentity("OBS\uFF61\u20D21"));
        assertEquals("OBS\u30021", LingxingOmsClient.normalizeIdentity("OBS\u3002\u04871"));
        // 双/三记号串贴逗号族整串吸收
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u064E,1"));
        assertEquals("OBS\u30011", LingxingOmsClient.normalizeIdentity("OBS\u3001\u0302\u1DC3\uFE231"));
        // 记号夹在真双逗号之间：双逗号保留、记号吸收
        assertEquals("OBS,,1", LingxingOmsClient.normalizeIdentity("OBS,\u05B2,1"));
        assertEquals("OBS,\u30011", LingxingOmsClient.normalizeIdentity("OBS,\u064E\u30011"));
        // 边缘记号贴中点变体/逗号两序统一，尾部同口径
        assertEquals("-OBS-1", LingxingOmsClient.normalizeIdentity("\u05B2\uFF65OBS-1"));
        assertEquals("-OBS-1", LingxingOmsClient.normalizeIdentity("\u0387\u064EOBS-1"));
        assertEquals(",OBS,1", LingxingOmsClient.normalizeIdentity("\u0302,OBS,1"));
        assertEquals("OBS-1-", LingxingOmsClient.normalizeIdentity("OBS-1\u1DC3\uFF65"));
        assertEquals("OBS,1,", LingxingOmsClient.normalizeIdentity("OBS,1,\uFE23"));
        // 币种两侧逗号族/中点变体双记号同口径
        assertEquals("U,SD", LingxingFeeReconciliationService.normalizeCurrency("U,\u05B2\u064ESD"));
        assertEquals("U-SD", LingxingFeeReconciliationService.normalizeCurrency("U\u0302\u1DC3\u0387SD"));
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B2\u03879", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS-9"));
        assertFalse(ex.get(0).contains("\u05B2"), "异常不含原组合记号");
        assertFalse(ex.get(0).contains("OBS--9"), "异常不含双连字符形");
    }

    @Test void genuineCommaFamilyKeptAndNoCollision() {
        // 真双逗号/逗号顿号连写保留不折叠（交叉 Deep93 未用组合）
        assertEquals("OBS,,1", LingxingOmsClient.normalizeIdentity("OBS,,1"));
        assertEquals("OBS,\u30011", LingxingOmsClient.normalizeIdentity("OBS,\u30011"));
        assertEquals("OBS\u3002\u30021", LingxingOmsClient.normalizeIdentity("OBS\u3002\u30021"));
        // 中点变体单独归一 '-'，与真单 OBS1/真逗号单不互撞
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\uFF651"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u03871"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS,1"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u0387\u05B28","customerCode":"AS\uFF0C\u064ED","currency":"U\u05B2\uFF65SD",
           "receiver":{"name":"Avi\u0387\u05B2Li","address":"9 \uFF65Main St"},
           "items":[{"sku":"SKU\u3002\u03021","qty":1,"productName":"gadget\uFF65\u05B2x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-8", cmd.externalOrderNo(), "拉取层单号中点变体贴记号吸收");
        assertEquals("LINGXING:OBS-8", cmd.businessIdentityKey());
        assertEquals("AS,D", cmd.storeCode(), "拉取层客户码全角逗号贴记号吸收、逗号保留");
        assertEquals("SKU\u30021", cmd.lines().get(0).externalSku(), "拉取层 SKU 句号贴记号吸收");
        assertEquals("Avi\u0387\u05B2Li", cmd.recipientName(), "自由文本姓名保留中点/记号原样");
        assertEquals("9 \uFF65Main St", cmd.recipientAddress());
        assertEquals("gadget\uFF65\u05B2x", cmd.lines().get(0).declaredName());
    }
}
