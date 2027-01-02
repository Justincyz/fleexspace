// 文件说明：QA 第185轮黑盒核验深挖九十五轮 D-184-01 修复——
// 符号族（©®°±×÷§¶†‡‰€£¥¢、全角货币符 U+FFE0/FFE1/FFE5、
// ★✓→、倒问号/倒叹号）贴组合记号吸收、本身保留真形，用
// Deep95 未用组合交叉验证（未用记号码点 05B2/064E/0302/1DC3/
// FE23/20D2/0487 跨段混排贴未聚合符号两序、双/三记号串、
// 符号族记号后序/夹真双符号/边缘两序、币种两侧、拉取层）；
// 真双符号保留、自由文本保留。只经公开 API 黑盒验证。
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

class LingxingConnectorQa185Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void symbolsAggregateAsOneOrder() {
        // Deep95 聚合用了 05B0 贴 ©/€/★/¿ 两序；QA185 交叉未用
        // 码点 05B2/064E/0302/1DC3/FE23/20D2 贴 ®/§/‰/¥ 两序与
        // 双/三记号串，四种符号各自聚合不拆单，币种贴记号同口径。
        String[] v = {"OBS\u05B2\u00AE1", "OBS\u00AE\u064E1", "OBS\u0302\u1DC3\u00AE1",
                      "OBS\u05B2\u00A72", "OBS\u00A7\uFE232", "OBS\u00A72",
                      "OBS\u20D2\u20303", "OBS\u2030\u04873", "OBS\u20303",
                      "OBS\u064E\u00A54", "OBS\u00A5\u05B2\u064E4", "OBS\u00A54"};
        String[] cur = {"U\u05B2\u00AESD", "U\u00AE\u064ESD", "U\u0302\u00AESD",
                        "U\u05B2\u00A7SD", "U\u00A7\uFE23SD", "U\u00A7SD",
                        "U\u20D2\u2030SD", "U\u2030\u0487SD", "U\u2030SD",
                        "U\u064E\u00A5SD", "U\u00A5\u05B2SD", "U\u00A5SD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS\u00AE1", new LocalFee(new BigDecimal("3.00"), "U\u00AESD"),
                "OBS\u00A72", new LocalFee(new BigDecimal("3.00"), "U\u00A7SD"),
                "OBS\u20303", new LocalFee(new BigDecimal("3.00"), "U\u2030SD"),
                "OBS\u00A54", new LocalFee(new BigDecimal("3.00"), "U\u00A5SD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(4, r.ordersCompared(), "符号贴记号吸收后只对照四单");
        assertEquals(4, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(4, look.size(), "查口每单只收归一单号一次");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void markAbsorbedBySymbolFamilyUnusedCombos() {
        // Deep95 验符号族多为 05B0 两序全表；QA185 交叉未用码点、
        // 双/三记号串、记号夹真双符号、边缘两序、币种两侧。
        assertEquals("OBS\u00B01", LingxingOmsClient.normalizeIdentity("OBS\u00B0\u05B21"));
        assertEquals("OBS\u00B11", LingxingOmsClient.normalizeIdentity("OBS\u064E\u00B11"));
        assertEquals("OBS\u00D71", LingxingOmsClient.normalizeIdentity("OBS\u0302\u00D71"));
        assertEquals("OBS\u00F71", LingxingOmsClient.normalizeIdentity("OBS\u00F7\u1DC31"));
        assertEquals("OBS\u00B61", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u064E\u00B61"));
        assertEquals("OBS\u20201", LingxingOmsClient.normalizeIdentity("OBS\u2020\uFE23\u20D21"));
        assertEquals("OBS\u20211", LingxingOmsClient.normalizeIdentity("OBS\u0487\u20211"));
        assertEquals("OBS\u00A31", LingxingOmsClient.normalizeIdentity("OBS\u05B2\uFFE11"));
        assertEquals("OBS\u00A21", LingxingOmsClient.normalizeIdentity("OBS\uFFE0\u064E1"));
        assertEquals("OBS\u00A51", LingxingOmsClient.normalizeIdentity("OBS\u0302\uFFE51"));
        assertEquals("OBS\u27131", LingxingOmsClient.normalizeIdentity("OBS\u2713\u1DC31"));
        assertEquals("OBS\u21921", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u21921"));
        assertEquals("OBS\u00A11", LingxingOmsClient.normalizeIdentity("OBS\u00A1\uFE231"));
        assertEquals("OBS\u20AC1", LingxingOmsClient.normalizeIdentity("OBS\u20D2\u20AC1"));
        assertEquals("OBS\u26051", LingxingOmsClient.normalizeIdentity("OBS\u2605\u04871"));
        assertEquals("OBS\u00BF1", LingxingOmsClient.normalizeIdentity("OBS\u064E\u00BF1"));
        // 记号夹在真双符号之间：双符号保留、记号吸收
        assertEquals("OBS\u00A9\u00A91", LingxingOmsClient.normalizeIdentity("OBS\u00A9\u05B2\u00A91"));
        assertEquals("OBS\u00A7\u00A91", LingxingOmsClient.normalizeIdentity("OBS\u00A7\u064E\u00A91"));
        assertEquals("OBS\u00A9\u00A71", LingxingOmsClient.normalizeIdentity("OBS\u00A9\u0302\u00A71"));
        // 边缘记号贴符号两序统一，尾部同口径
        assertEquals("\u00AEOBS\u00AE1", LingxingOmsClient.normalizeIdentity("\u05B2\u00AEOBS\u00AE1"));
        assertEquals("\u00A7OBS\u00A71", LingxingOmsClient.normalizeIdentity("\u00A7\u064EOBS\u00A71"));
        assertEquals("OBS\u00AE1\u00AE", LingxingOmsClient.normalizeIdentity("OBS\u00AE1\u00AE\u1DC3"));
        assertEquals("OBS\u00A91\u00A9", LingxingOmsClient.normalizeIdentity("OBS\u00A91\u00A9\uFE23"));
        // 币种两侧符号族/全角货币符双记号同口径
        assertEquals("U\u00AESD", LingxingFeeReconciliationService.normalizeCurrency("U\u00AE\u05B2\u064ESD"));
        assertEquals("U\u00A7SD", LingxingFeeReconciliationService.normalizeCurrency("U\u0302\u1DC3\u00A7SD"));
        assertEquals("U\u00A5SD", LingxingFeeReconciliationService.normalizeCurrency("U\uFFE5\uFE23SD"));
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B2\u20309", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS\u20309"));
        assertFalse(ex.get(0).contains("\u05B2"), "异常不含原组合记号");
        assertFalse(ex.get(0).contains("OBS-\u20309"), "异常不含多连字符形");
    }

    @Test void genuineSymbolsKeptAndNoCollision() {
        // 真双符号/混合连写保留不折叠（交叉 Deep95 未用组合）
        assertEquals("OBS\u00AE\u00AE1", LingxingOmsClient.normalizeIdentity("OBS\u00AE\u00AE1"));
        assertEquals("OBS\u00AE\u00A71", LingxingOmsClient.normalizeIdentity("OBS\u00AE\u00A71"));
        assertEquals("OBS\u00A7\u00A71", LingxingOmsClient.normalizeIdentity("OBS\u00A7\u00A71"));
        assertEquals("OBS\u2030\u20301", LingxingOmsClient.normalizeIdentity("OBS\u2030\u20301"));
        assertEquals("OBS\u00A5\u00A51", LingxingOmsClient.normalizeIdentity("OBS\u00A5\u00A51"));
        // 全角货币符单独归一真形，与真单 OBS1 不互撞
        assertEquals("OBS\u00A51", LingxingOmsClient.normalizeIdentity("OBS\uFFE51"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
        // 全角字母/数字为内容字符：记号贴其前仍生成单个 '-'
        assertEquals("OBS-A1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\uFF211"));
        assertEquals("OBS-11", LingxingOmsClient.normalizeIdentity("OBS\u064E\uFF111"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u00AE\u05B28","customerCode":"AS\u00A7\u064ED","currency":"U\u05B2\u00AESD",
           "receiver":{"name":"Avi\u00AE\u05B2Li","address":"9 \u2030Main St"},
           "items":[{"sku":"SKU\uFFE5\u03021","qty":1,"productName":"gadget\u00A5\u05B2x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u00AE8", cmd.externalOrderNo(), "拉取层单号符号贴记号吸收");
        assertEquals("LINGXING:OBS\u00AE8", cmd.businessIdentityKey());
        assertEquals("AS\u00A7D", cmd.storeCode(), "拉取层客户码符号贴记号吸收、符号保留");
        assertEquals("SKU\u00A51", cmd.lines().get(0).externalSku(), "拉取层 SKU 全角货币符贴记号吸收");
        assertEquals("Avi\u00AE\u05B2Li", cmd.recipientName(), "自由文本姓名保留符号/记号原样");
        assertEquals("9 \u2030Main St", cmd.recipientAddress());
        assertEquals("gadget\u00A5\u05B2x", cmd.lines().get(0).declaredName());
    }
}
