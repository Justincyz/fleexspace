// 文件说明：QA 第182轮黑盒核验深挖九十二轮 D-181-01 修复——
// 组合记号串贴分隔符吸收、双记号单连字符，用 Deep92 未用组合
// 交叉验证（未用记号码点跨段混排贴真分隔符 ; | ~ \ . " `、
// 三记号串、记号夹双分隔符、边缘两序、币种两侧、拉取层）；
// 真双分隔符保留、自由文本保留原样。只经公开 API 黑盒验证。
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

class LingxingConnectorQa182Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void markAdjacentVariantsAggregateAsOneOrder() {
        // Deep92 聚合用了 05B0/0652 贴连字符与双/三记号；QA182 交叉
        // 未用码点 05B1/064D/0301/1DC2/FE22/20D1/0486 贴连字符两序、
        // 双记号跨段、三记号串，与真单同单聚合，币种边缘记号同口径。
        String[] v = {"OBS-\u05B11", "OBS\u064D-1", "OBS\u0301\u1DC21",
                      "OBS\uFE22\u20D1\u04861", "OBS\u05B11", "OBS-1"};
        String[] cur = {"\u05B1USD", "USD\u064D", "USD", "USD", "USD", "USD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("6.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(1, r.ordersCompared(), "记号贴分隔符吸收后只对照一单");
        assertEquals(1, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(List.of("OBS-1"), look, "查口只收归一单号一次，不带双连字符");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void markAbsorbedByOtherTrueSeparators() {
        // Deep92 验 _ / : ' 与空格/变体形；QA182 交叉 ; | ~ \ . " `
        // 两序吸收、分隔符本身保留，及记号夹双分隔符与边缘两序。
        assertEquals("OBS;1", LingxingOmsClient.normalizeIdentity("OBS\u05B1;1"));
        assertEquals("OBS;1", LingxingOmsClient.normalizeIdentity("OBS;\u064D1"));
        assertEquals("OBS|1", LingxingOmsClient.normalizeIdentity("OBS\u0301|1"));
        assertEquals("OBS|1", LingxingOmsClient.normalizeIdentity("OBS|\u1DC21"));
        assertEquals("OBS~1", LingxingOmsClient.normalizeIdentity("OBS\uFE22~1"));
        assertEquals("OBS~1", LingxingOmsClient.normalizeIdentity("OBS~\u20D11"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\u0486\\1"));
        assertEquals("OBS\\1", LingxingOmsClient.normalizeIdentity("OBS\\\u05B11"));
        assertEquals("OBS.1", LingxingOmsClient.normalizeIdentity("OBS\u064D.1"));
        assertEquals("OBS.1", LingxingOmsClient.normalizeIdentity("OBS.\u03011"));
        assertEquals("OBS\"1", LingxingOmsClient.normalizeIdentity("OBS\"\u05B11"));
        assertEquals("OBS`1", LingxingOmsClient.normalizeIdentity("OBS\u064D`1"));
        // 记号夹在真双分隔符之间：双分隔符保留、记号吸收
        assertEquals("OBS--1", LingxingOmsClient.normalizeIdentity("OBS-\u05B1-1"));
        assertEquals("OBS_-1", LingxingOmsClient.normalizeIdentity("OBS_\u064D-1"));
        // 边缘记号贴连字符两序统一，尾部同口径
        assertEquals("-OBS-1", LingxingOmsClient.normalizeIdentity("\u05B1-OBS-1"));
        assertEquals("-OBS-1", LingxingOmsClient.normalizeIdentity("-\u064DOBS-1"));
        assertEquals("OBS-1-", LingxingOmsClient.normalizeIdentity("OBS-1-\u0301"));
        assertEquals("OBS-1-", LingxingOmsClient.normalizeIdentity("OBS-1\u1DC2-"));
        // 记号贴空格与行分隔符统一单空格形（交叉未用码点）
        assertEquals("OBS 1", LingxingOmsClient.normalizeIdentity("OBS\u05B1 1"));
        assertEquals("OBS 1", LingxingOmsClient.normalizeIdentity("OBS \u064D1"));
        assertEquals("OBS 1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u20291"));
        // 币种两侧双记号单连字符
        assertEquals("U-SD", LingxingFeeReconciliationService.normalizeCurrency("U\u05B1\u064DSD"));
        assertEquals("US-D", LingxingFeeReconciliationService.normalizeCurrency("US-\u0301D"));
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B1\u064D9", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS-9"));
        assertFalse(ex.get(0).contains("\u05B1"), "异常不含原组合记号");
        assertFalse(ex.get(0).contains("OBS--9"), "异常不含双连字符形");
    }

    @Test void genuineDoubleSeparatorsKeptAndNoCollision() {
        // 真双分隔符保留不折叠（交叉 Deep92 未用组合）
        assertEquals("OBS--1", LingxingOmsClient.normalizeIdentity("OBS--1"));
        assertEquals("OBS;;1", LingxingOmsClient.normalizeIdentity("OBS;;1"));
        assertEquals("OBS..1", LingxingOmsClient.normalizeIdentity("OBS..1"));
        // 内部单记号归一 '-'，与真单 OBS1 不互撞
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B11"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS;\u05B18","customerCode":"AS\u064D\u0301D","currency":"U\u05B1-SD",
           "receiver":{"name":"Avi;\u05B1Li","address":"9 \u064DMain St"},
           "items":[{"sku":"SKU|\u03011","qty":1,"productName":"gadget\u05B1\u064Dx"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS;8", cmd.externalOrderNo(), "拉取层单号记号贴分号吸收");
        assertEquals("LINGXING:OBS;8", cmd.businessIdentityKey());
        assertEquals("AS-D", cmd.storeCode(), "拉取层客户码双记号单连字符");
        assertEquals("SKU|1", cmd.lines().get(0).externalSku(), "拉取层 SKU 记号贴竖线吸收");
        assertEquals("Avi;\u05B1Li", cmd.recipientName(), "自由文本姓名保留记号原样");
        assertEquals("9 \u064DMain St", cmd.recipientAddress());
        assertEquals("gadget\u05B1\u064Dx", cmd.lines().get(0).declaredName());
    }
}
