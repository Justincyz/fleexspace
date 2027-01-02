// 文件说明：QA 第187轮黑盒核验深挖九十七轮 D-186-01 修复——
// 其余符号族按 Unicode 类别 S 类通则贴组合记号吸收、本身保留
// 真形，用 Deep97 未用组合交叉验证（未用记号码点 05B4/064B/
// 0301/1DC4/FE20/20D0/0488 跨段混排贴 ₴/∃/↗/✉/□/☁ 两序、
// 双/三记号串、记号夹真双符号、边缘两序、币种两侧、拉取层）；
// 内容字符与不可见符不纳入吸收、不互撞，自由文本保留。
// 只经公开 API。来源：qa/reports/QA核验报告-第186轮-深挖九十六轮黑盒.md。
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

class LingxingConnectorQa187Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void symbolsAggregateAsOneOrder() {
        // Deep97 聚合用了 05B0 贴 ₱/∀/↖/✂/■/☀ 两序；QA187 交叉
        // 未用码点 05B4/064B/0301/1DC4/FE20/20D0 贴 ₴/∃/↗/✉/□/☁
        // 两序与双/三记号串，六种符号各自聚合，币种贴记号同口径。
        String[] v = {"OBS\u05B4\u20B41", "OBS\u20B4\u064B1", "OBS\u0301\u1DC4\u20B41",
                      "OBS\u05B4\u22032", "OBS\u2203\uFE202", "OBS\u22032",
                      "OBS\u20D0\u21973", "OBS\u2197\u04883", "OBS\u21973",
                      "OBS\u064B\u27094", "OBS\u2709\u05B4\u064B4", "OBS\u27094",
                      "OBS\u0301\u25A15", "OBS\u25A1\u1DC45", "OBS\u25A15",
                      "OBS\uFE20\u26016", "OBS\u2601\u20D06", "OBS\u26016"};
        String[] cur = {"U\u05B4\u20B4SD", "U\u20B4\u064BSD", "U\u0301\u20B4SD",
                        "U\u05B4\u2203SD", "U\u2203\uFE20SD", "U\u2203SD",
                        "U\u20D0\u2197SD", "U\u2197\u0488SD", "U\u2197SD",
                        "U\u064B\u2709SD", "U\u2709\u05B4SD", "U\u2709SD",
                        "U\u0301\u25A1SD", "U\u25A1\u1DC4SD", "U\u25A1SD",
                        "U\uFE20\u2601SD", "U\u2601\u20D0SD", "U\u2601SD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS\u20B41", new LocalFee(new BigDecimal("3.00"), "U\u20B4SD"),
                "OBS\u22032", new LocalFee(new BigDecimal("3.00"), "U\u2203SD"),
                "OBS\u21973", new LocalFee(new BigDecimal("3.00"), "U\u2197SD"),
                "OBS\u27094", new LocalFee(new BigDecimal("3.00"), "U\u2709SD"),
                "OBS\u25A15", new LocalFee(new BigDecimal("3.00"), "U\u25A1SD"),
                "OBS\u26016", new LocalFee(new BigDecimal("3.00"), "U\u2601SD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(6, r.ordersCompared(), "符号贴记号吸收后只对照六单");
        assertEquals(6, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(6, look.size(), "查口每单只收归一单号一次");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void markAbsorbedUnusedCombos() {
        // Deep97 验全表多为 05B0 两序；QA187 交叉未用码点、
        // 双/三记号串、记号夹真双符号、边缘两序、币种两侧。
        assertEquals("OBS\u20B81", LingxingOmsClient.normalizeIdentity("OBS\u20B8\u05B41"));
        assertEquals("OBS\u20BC1", LingxingOmsClient.normalizeIdentity("OBS\u064B\u20BC1"));
        assertEquals("OBS\u20BE1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u20BE1"));
        assertEquals("OBS\u22051", LingxingOmsClient.normalizeIdentity("OBS\u2205\u1DC41"));
        assertEquals("OBS\u22081", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u064B\u22081"));
        assertEquals("OBS\u220F1", LingxingOmsClient.normalizeIdentity("OBS\u220F\uFE20\u20D01"));
        assertEquals("OBS\u222B1", LingxingOmsClient.normalizeIdentity("OBS\u0488\u222B1"));
        assertEquals("OBS\u22021", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u22021"));
        assertEquals("OBS\u22071", LingxingOmsClient.normalizeIdentity("OBS\u2207\u064B1"));
        assertEquals("OBS\u221D1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u221D1"));
        assertEquals("OBS\u22201", LingxingOmsClient.normalizeIdentity("OBS\u2220\u1DC41"));
        assertEquals("OBS\u22271", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u22271"));
        assertEquals("OBS\u22281", LingxingOmsClient.normalizeIdentity("OBS\u2228\uFE201"));
        assertEquals("OBS\u22291", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u22291"));
        assertEquals("OBS\u222A1", LingxingOmsClient.normalizeIdentity("OBS\u222A\u04881"));
        assertEquals("OBS\u22821", LingxingOmsClient.normalizeIdentity("OBS\u064B\u22821"));
        assertEquals("OBS\u22831", LingxingOmsClient.normalizeIdentity("OBS\u2283\u05B41"));
        assertEquals("OBS\u22861", LingxingOmsClient.normalizeIdentity("OBS\u0301\u22861"));
        assertEquals("OBS\u22871", LingxingOmsClient.normalizeIdentity("OBS\u2287\u1DC41"));
        assertEquals("OBS\u22951", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u22951"));
        assertEquals("OBS\u22971", LingxingOmsClient.normalizeIdentity("OBS\u2297\uFE201"));
        assertEquals("OBS\u22A51", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u22A51"));
        assertEquals("OBS\u22EF1", LingxingOmsClient.normalizeIdentity("OBS\u22EF\u04881"));
        assertEquals("OBS\u21981", LingxingOmsClient.normalizeIdentity("OBS\u064B\u21981"));
        assertEquals("OBS\u21991", LingxingOmsClient.normalizeIdentity("OBS\u2199\u05B41"));
        assertEquals("OBS\u21A91", LingxingOmsClient.normalizeIdentity("OBS\u0301\u21A91"));
        assertEquals("OBS\u21AA1", LingxingOmsClient.normalizeIdentity("OBS\u21AA\u1DC41"));
        assertEquals("OBS\u21D01", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u21D01"));
        assertEquals("OBS\u21D11", LingxingOmsClient.normalizeIdentity("OBS\u21D1\uFE201"));
        assertEquals("OBS\u21D31", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u21D31"));
        assertEquals("OBS\u21D41", LingxingOmsClient.normalizeIdentity("OBS\u21D4\u04881"));
        assertEquals("OBS\u29341", LingxingOmsClient.normalizeIdentity("OBS\u064B\u29341"));
        assertEquals("OBS\u29351", LingxingOmsClient.normalizeIdentity("OBS\u2935\u05B41"));
        assertEquals("OBS\u2B051", LingxingOmsClient.normalizeIdentity("OBS\u0301\u2B051"));
        assertEquals("OBS\u2B061", LingxingOmsClient.normalizeIdentity("OBS\u2B06\u1DC41"));
        assertEquals("OBS\u2B071", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u2B071"));
        assertEquals("OBS\u270F1", LingxingOmsClient.normalizeIdentity("OBS\u270F\uFE201"));
        assertEquals("OBS\u27121", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u27121"));
        assertEquals("OBS\u27161", LingxingOmsClient.normalizeIdentity("OBS\u2716\u04881"));
        assertEquals("OBS\u271A1", LingxingOmsClient.normalizeIdentity("OBS\u064B\u271A1"));
        assertEquals("OBS\u271C1", LingxingOmsClient.normalizeIdentity("OBS\u271C\u05B41"));
        assertEquals("OBS\u271D1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u271D1"));
        assertEquals("OBS\u27201", LingxingOmsClient.normalizeIdentity("OBS\u2720\u1DC41"));
        assertEquals("OBS\u27211", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u27211"));
        assertEquals("OBS\u27221", LingxingOmsClient.normalizeIdentity("OBS\u2722\uFE201"));
        assertEquals("OBS\u27231", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u27231"));
        assertEquals("OBS\u27241", LingxingOmsClient.normalizeIdentity("OBS\u2724\u04881"));
        assertEquals("OBS\u27251", LingxingOmsClient.normalizeIdentity("OBS\u064B\u27251"));
        assertEquals("OBS\u27261", LingxingOmsClient.normalizeIdentity("OBS\u2726\u05B41"));
        assertEquals("OBS\u27271", LingxingOmsClient.normalizeIdentity("OBS\u0301\u27271"));
        assertEquals("OBS\u27291", LingxingOmsClient.normalizeIdentity("OBS\u2729\u1DC41"));
        assertEquals("OBS\u272A1", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u272A1"));
        assertEquals("OBS\u27081", LingxingOmsClient.normalizeIdentity("OBS\u2708\uFE201"));
        assertEquals("OBS\u25B21", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u25B21"));
        assertEquals("OBS\u25B31", LingxingOmsClient.normalizeIdentity("OBS\u25B3\u04881"));
        assertEquals("OBS\u25C61", LingxingOmsClient.normalizeIdentity("OBS\u064B\u25C61"));
        assertEquals("OBS\u25C71", LingxingOmsClient.normalizeIdentity("OBS\u25C7\u05B41"));
        assertEquals("OBS\u25CB1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u25CB1"));
        assertEquals("OBS\u25CF1", LingxingOmsClient.normalizeIdentity("OBS\u25CF\u1DC41"));
        assertEquals("OBS\u25CE1", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u25CE1"));
        assertEquals("OBS\u2B1B1", LingxingOmsClient.normalizeIdentity("OBS\u2B1B\uFE201"));
        assertEquals("OBS\u2B1C1", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u2B1C1"));
        assertEquals("OBS\u2B501", LingxingOmsClient.normalizeIdentity("OBS\u2B50\u04881"));
        assertEquals("OBS\u2B551", LingxingOmsClient.normalizeIdentity("OBS\u064B\u2B551"));
        assertEquals("OBS\u26021", LingxingOmsClient.normalizeIdentity("OBS\u2602\u05B41"));
        assertEquals("OBS\u26031", LingxingOmsClient.normalizeIdentity("OBS\u0301\u26031"));
        assertEquals("OBS\u260E1", LingxingOmsClient.normalizeIdentity("OBS\u260E\u1DC41"));
        assertEquals("OBS\u26141", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u26141"));
        assertEquals("OBS\u26151", LingxingOmsClient.normalizeIdentity("OBS\u2615\uFE201"));
        assertEquals("OBS\u26221", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u26221"));
        assertEquals("OBS\u26261", LingxingOmsClient.normalizeIdentity("OBS\u2626\u04881"));
        assertEquals("OBS\u262A1", LingxingOmsClient.normalizeIdentity("OBS\u064B\u262A1"));
        assertEquals("OBS\u262E1", LingxingOmsClient.normalizeIdentity("OBS\u262E\u05B41"));
        assertEquals("OBS\u262F1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u262F1"));
        assertEquals("OBS\u26381", LingxingOmsClient.normalizeIdentity("OBS\u2638\u1DC41"));
        assertEquals("OBS\u263A1", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u263A1"));
        assertEquals("OBS\u26401", LingxingOmsClient.normalizeIdentity("OBS\u2640\uFE201"));
        assertEquals("OBS\u26421", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u26421"));
        assertEquals("OBS\u265E1", LingxingOmsClient.normalizeIdentity("OBS\u265E\u04881"));
        assertEquals("OBS\u26681", LingxingOmsClient.normalizeIdentity("OBS\u064B\u26681"));
        assertEquals("OBS\u267B1", LingxingOmsClient.normalizeIdentity("OBS\u267B\u05B41"));
        assertEquals("OBS\u267F1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u267F1"));
        assertEquals("OBS\u26931", LingxingOmsClient.normalizeIdentity("OBS\u2693\u1DC41"));
        assertEquals("OBS\u26961", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u26961"));
        assertEquals("OBS\u26991", LingxingOmsClient.normalizeIdentity("OBS\u2699\uFE201"));
        assertEquals("OBS\u26A01", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u26A01"));
        assertEquals("OBS\u26A11", LingxingOmsClient.normalizeIdentity("OBS\u26A1\u04881"));
        assertEquals("OBS\u26AA1", LingxingOmsClient.normalizeIdentity("OBS\u064B\u26AA1"));
        assertEquals("OBS\u26AB1", LingxingOmsClient.normalizeIdentity("OBS\u26AB\u05B41"));
        assertEquals("OBS\u26BD1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u26BD1"));
        assertEquals("OBS\u26BE1", LingxingOmsClient.normalizeIdentity("OBS\u26BE\u1DC41"));
        assertEquals("OBS\u26C41", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u26C41"));
        assertEquals("OBS\u26C51", LingxingOmsClient.normalizeIdentity("OBS\u26C5\uFE201"));
        assertEquals("OBS\u26CE1", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u26CE1"));
        assertEquals("OBS\u26CF1", LingxingOmsClient.normalizeIdentity("OBS\u26CF\u04881"));
        assertEquals("OBS\u26D41", LingxingOmsClient.normalizeIdentity("OBS\u064B\u26D41"));
        assertEquals("OBS\u26E91", LingxingOmsClient.normalizeIdentity("OBS\u26E9\u05B41"));
        assertEquals("OBS\u26EA1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u26EA1"));
        assertEquals("OBS\u26F21", LingxingOmsClient.normalizeIdentity("OBS\u26F2\u1DC41"));
        assertEquals("OBS\u26F31", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u26F31"));
        assertEquals("OBS\u26F51", LingxingOmsClient.normalizeIdentity("OBS\u26F5\uFE201"));
        assertEquals("OBS\u26FA1", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u26FA1"));
        assertEquals("OBS\u26FD1", LingxingOmsClient.normalizeIdentity("OBS\u26FD\u04881"));
        assertEquals("OBS\u23181", LingxingOmsClient.normalizeIdentity("OBS\u064B\u23181"));
        assertEquals("OBS\u23001", LingxingOmsClient.normalizeIdentity("OBS\u2300\u05B41"));
        assertEquals("OBS\u231A1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u231A1"));
        assertEquals("OBS\u23F01", LingxingOmsClient.normalizeIdentity("OBS\u23F0\u1DC41"));
        assertEquals("OBS\u23E91", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u23E91"));
        assertEquals("OBS\u23EA1", LingxingOmsClient.normalizeIdentity("OBS\u23EA\uFE201"));
        assertEquals("OBS\u23EB1", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u23EB1"));
        assertEquals("OBS\u23EC1", LingxingOmsClient.normalizeIdentity("OBS\u23EC\u04881"));
        assertEquals("OBS\u23ED1", LingxingOmsClient.normalizeIdentity("OBS\u064B\u23ED1"));
        assertEquals("OBS\u23EE1", LingxingOmsClient.normalizeIdentity("OBS\u23EE\u05B41"));
        assertEquals("OBS\u23F11", LingxingOmsClient.normalizeIdentity("OBS\u0301\u23F11"));
        assertEquals("OBS\u23F21", LingxingOmsClient.normalizeIdentity("OBS\u23F2\u1DC41"));
        assertEquals("OBS\u23F31", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u23F31"));
        assertEquals("OBS\u23F81", LingxingOmsClient.normalizeIdentity("OBS\u23F8\uFE201"));
        assertEquals("OBS\u23F91", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u23F91"));
        assertEquals("OBS\u23FA1", LingxingOmsClient.normalizeIdentity("OBS\u23FA\u04881"));
        assertEquals("OBS\u23FB1", LingxingOmsClient.normalizeIdentity("OBS\u064B\u23FB1"));
        assertEquals("OBS\u23FC1", LingxingOmsClient.normalizeIdentity("OBS\u23FC\u05B41"));
        assertEquals("OBS\u23FD1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u23FD1"));
        assertEquals("OBS\u23FE1", LingxingOmsClient.normalizeIdentity("OBS\u23FE\u1DC41"));
        assertEquals("OBS\u23FF1", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u23FF1"));
        // 〰〽 非 S 类显式补入、㊗㊙ NFKC 后吸收：未用码点组合
        assertEquals("OBS\u30301", LingxingOmsClient.normalizeIdentity("OBS\u3030\u05B4\u064B1"));
        assertEquals("OBS\u303D1", LingxingOmsClient.normalizeIdentity("OBS\u0301\u1DC4\u303D1"));
        assertEquals("OBS\u795D1", LingxingOmsClient.normalizeIdentity("OBS\u3297\uFE201"));
        assertEquals("OBS\u79D81", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u32991"));
        // 记号夹在真双符号之间：双符号保留、记号吸收
        assertEquals("OBS\u20B4\u20B41", LingxingOmsClient.normalizeIdentity("OBS\u20B4\u05B4\u20B41"));
        assertEquals("OBS\u2203\u21971", LingxingOmsClient.normalizeIdentity("OBS\u2203\u064B\u21971"));
        assertEquals("OBS\u2709\u25A11", LingxingOmsClient.normalizeIdentity("OBS\u2709\u0301\u25A11"));
        // 边缘记号贴符号两序统一，尾部同口径
        assertEquals("\u20B4OBS\u20B41", LingxingOmsClient.normalizeIdentity("\u05B4\u20B4OBS\u20B41"));
        assertEquals("\u2203OBS\u22031", LingxingOmsClient.normalizeIdentity("\u2203\u064BOBS\u22031"));
        assertEquals("OBS\u21971\u2197", LingxingOmsClient.normalizeIdentity("OBS\u21971\u2197\u1DC4"));
        assertEquals("OBS\u27091\u2709", LingxingOmsClient.normalizeIdentity("OBS\u27091\u2709\uFE20"));
        // 币种两侧符号族/〰/㊗ 双记号同口径
        assertEquals("U\u20B4SD", LingxingFeeReconciliationService.normalizeCurrency("U\u20B4\u05B4\u064BSD"));
        assertEquals("U\u2203SD", LingxingFeeReconciliationService.normalizeCurrency("U\u0301\u1DC4\u2203SD"));
        assertEquals("U\u3030SD", LingxingFeeReconciliationService.normalizeCurrency("U\u3030\uFE20SD"));
        assertEquals("U\u795DSD", LingxingFeeReconciliationService.normalizeCurrency("U\u3297\u20D0SD"));
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B4\u26A09", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS\u26A09"));
        assertFalse(ex.get(0).contains("\u05B4"), "异常不含原组合记号");
        assertFalse(ex.get(0).contains("OBS-\u26A09"), "异常不含多连字符形");
    }

    @Test void genuineKeptAndNoCollision() {
        // 真双符号/混合连写保留不折叠（交叉 Deep97 未用组合）
        assertEquals("OBS\u20B4\u20B41", LingxingOmsClient.normalizeIdentity("OBS\u20B4\u20B41"));
        assertEquals("OBS\u2203\u21971", LingxingOmsClient.normalizeIdentity("OBS\u2203\u21971"));
        assertEquals("OBS\u2709\u27091", LingxingOmsClient.normalizeIdentity("OBS\u2709\u27091"));
        assertEquals("OBS\u3030\u303D1", LingxingOmsClient.normalizeIdentity("OBS\u3030\u303D1"));
        // 内容字符交叉未用码点：记号贴其前仍生成单个 '-' 不互撞
        assertEquals("OBS-b1", LingxingOmsClient.normalizeIdentity("OBS\u05B4\u24D11"));
        assertEquals("OBS-\u00B0C1", LingxingOmsClient.normalizeIdentity("OBS\u064B\u21031"));
        assertEquals("OBS-m21", LingxingOmsClient.normalizeIdentity("OBS\u0301\u33A11"));
        assertEquals("OBS-TM1", LingxingOmsClient.normalizeIdentity("OBS\u1DC4\u21221"));
        assertEquals("OBS-No1", LingxingOmsClient.normalizeIdentity("OBS\uFE20\u21161"));
        assertEquals("OBS-o1", LingxingOmsClient.normalizeIdentity("OBS\u20D0\u00BA1"));
        // 不可见符号 U+FFFD 未用码点组合维持移除不吸收
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B4\uFFFD1"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\uFFFD\u064B1"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u20B4\u05B48","customerCode":"AS\u2203\u064BD","currency":"U\u05B4\u20B4SD",
           "receiver":{"name":"Avi\u20B4\u05B4Li","address":"9 \u26A0Main St"},
           "items":[{"sku":"SKU\u303D\u03011","qty":1,"productName":"gadget\u2197\u05B4x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u20B48", cmd.externalOrderNo(), "拉取层单号符号贴记号吸收");
        assertEquals("LINGXING:OBS\u20B48", cmd.businessIdentityKey());
        assertEquals("AS\u2203D", cmd.storeCode(), "拉取层客户码符号贴记号吸收、符号保留");
        assertEquals("SKU\u303D1", cmd.lines().get(0).externalSku(), "拉取层 SKU 〽 贴记号吸收");
        assertEquals("Avi\u20B4\u05B4Li", cmd.recipientName(), "自由文本姓名保留符号/记号原样");
        assertEquals("9 \u26A0Main St", cmd.recipientAddress());
        assertEquals("gadget\u2197\u05B4x", cmd.lines().get(0).declaredName());
    }
}
