// 文件说明：QA 第181轮黑盒核验深挖九十一轮 D-180-01 修复——
// 枚举段组合记号边缘填充去除统一 + U+2028/U+2029/U+1680
// 内部空格归一，用 Deep91 未用组合交叉验证（边缘未用码点
// 跨段混排、内部记号与边缘记号同单、行/段/Ogham 空格与
// 边缘记号混写、币种两侧、拉取层、可见分隔符边缘保留）；
// 自由文本保留原样。只经公开 API 黑盒验证。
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

class LingxingConnectorQa181Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void edgeMarkVariantsAggregateAsOneOrder() {
        // Deep91 聚合边缘用了 0591/064B/0E31/17B4/0300/FB1E/1AB0/
        // 20D0；QA181 交叉边缘未用码点 05B0/0652/0E34/1D166/
        // 2CF0/A8E5/10378/0485/FE21/1DC1 与通则例 09BE/0F71，
        // 并混内部记号写法与真单写法，聚合一单 matched 不拆单，
        // 币种边缘记号同口径。
        String[] v = {"\u05B0OBS-1", "OBS-1\u0652", "\u0E34OBS-1\uD834\uDD66",
                      "\u2CF0OBS-1\uA8E5", "\uD800\uDF78OBS-1", "OBS-1\u0485",
                      "\uFE21OBS-1\u1DC1", "\u09BEOBS-1\u0F71",
                      "OBS\u05921", "OBS-1"};
        String[] cur = {"\u05B0USD", "USD\u0652", "USD", "\u2CF0USD\uA8E5",
                        "USD", "USD\u0485", "USD", "USD", "USD", "USD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("10.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(1, r.ordersCompared(), "边缘组合记号去除后只对照一单");
        assertEquals(1, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(List.of("OBS-1"), look, "查口只收归一单号一次，不带首尾连字符");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void lineParagraphOghamMixedWithEdgeMarks() {
        // 行/段/Ogham 空格内部归一普通空格，与边缘组合记号混写
        // 同单聚合；Deep91 单验三符，QA181 交叉混排与边缘位置。
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS 1",
                new LocalFee(new BigDecimal("5.00"), "USD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(
                        fee("\u05B0OBS\u20281\u0652", "1.00", "USD"),
                        fee("OBS\u20291", "1.00", "\u2028USD"),
                        fee("OBS\u16801", "1.00", "USD\u1680"),
                        fee("\u2029OBS 1\u2028", "1.00", "USD"),
                        fee("OBS 1", "1.00", "USD")),
                        no -> { look.add(no);
                                return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(1, r.ordersCompared());
        assertEquals(1, r.matched());
        assertEquals(List.of("OBS 1"), look, "查口只收归一单号一次");
        assertTrue(ex.isEmpty());
        // 币种内部三符两侧对称（Deep91 验 U+2028/U+1680，交叉 U+2029）
        assertEquals("U SD", LingxingFeeReconciliationService.normalizeCurrency("U\u2029SD"));
        assertEquals("USD", LingxingFeeReconciliationService.normalizeCurrency("\u1680USD\u2029"));
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("\u05B0OBS\u20289\u0652", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS 9"));
        assertFalse(ex.get(0).contains("\u05B0"), "异常不含原组合记号");
        assertFalse(ex.get(0).contains("\u2028"), "异常不含原行分隔符");
    }

    @Test void currencyBothSidesAndPureMarksMissing() {
        // 本地侧币种边缘记号与领星侧同口径；纯组合记号视同缺失
        // （Deep91 验全段串，QA181 交叉单记号与混段串）。
        assertEquals("USD", LingxingFeeReconciliationService.normalizeCurrency("\u05B0USD\u0652"));
        assertEquals("", LingxingOmsClient.normalizeIdentity("\u05B0"));
        assertEquals("", LingxingOmsClient.normalizeIdentity("\u05B0\u0652\u0E34\u09BE"));
        // 内部记号仍归一 '-'，与真单 OBS1 不互撞（交叉未用码点）
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B01"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u04851"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"\u05B0OBS-7\u0652","customerCode":"\u0E34ASD\u2CF0","currency":"\uA8E5USD",
           "receiver":{"name":"Avi\u2029Li\u1680Na","address":"9\u2028Oak Ave"},
           "items":[{"sku":"\u0485SKU-3\uFE21","qty":1,"productName":"gadget\u2029x\u1680y"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-7", cmd.externalOrderNo(), "拉取层单号边缘记号去除");
        assertEquals("LINGXING:OBS-7", cmd.businessIdentityKey());
        assertEquals("ASD", cmd.storeCode(), "拉取层客户码边缘记号去除");
        assertEquals("SKU-3", cmd.lines().get(0).externalSku());
        assertEquals("Avi\u2029Li\u1680Na", cmd.recipientName(), "自由文本姓名保留段分隔符/Ogham 空格原样");
        assertEquals("9\u2028Oak Ave", cmd.recipientAddress());
        assertEquals("gadget\u2029x\u1680y", cmd.lines().get(0).declaredName());
        // 可见分隔符边缘仍归一 '-'（Deep91 验 16EC/A700/2017，
        // QA181 交叉 16ED/A71F 与真下划线边缘保留）
        assertEquals("OBS-1-", LingxingOmsClient.normalizeIdentity("OBS-1\u16ED"));
        assertEquals("-OBS-1", LingxingOmsClient.normalizeIdentity("\uA71FOBS-1"));
        assertEquals("_OBS-1", LingxingOmsClient.normalizeIdentity("_OBS-1"));
    }
}
