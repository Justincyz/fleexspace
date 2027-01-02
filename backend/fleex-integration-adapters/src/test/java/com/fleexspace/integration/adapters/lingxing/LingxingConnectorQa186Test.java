// 文件说明：QA 第186轮黑盒核验深挖九十六轮 D-185-01 修复——
// 其余符号族（¤¬、货币符 ₹₽₩₿₺、数学符 ∑√∞≈≠≤≥、装饰符
// ☆✔✗♥♠♣♦♪、箭头 ←↑↓↔⇒、‱‸※℮ 与全角 ￢￦）贴组合记号
// 吸收、本身保留真形，全角断线 ￤/间距克隆符 ¨¯´¸￣ 归一单个
// '-'，用 Deep96 未用组合交叉验证（未用记号码点 05B2/064E/
// 0302/1DC3/FE23/20D2/0487 跨段混排贴未聚合符号两序、双/三
// 记号串、记号夹真双符号、边缘两序、币种两侧、拉取层）；
// 内容字符不误撞、真双符号保留、自由文本保留。只经公开 API。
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

class LingxingConnectorQa186Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void symbolsAggregateAsOneOrder() {
        // Deep96 聚合用了 05B0 贴 ¤/₹/☆/←/￤/¨ 两序；QA186 交叉
        // 未用码点 05B2/064E/0302/1DC3/FE23/20D2 贴 ¬/₽/✔/⇒
        // 两序与双/三记号串，四种符号各自聚合，币种贴记号同口径。
        String[] v = {"OBS\u05B2\u00AC1", "OBS\u00AC\u064E1", "OBS\u0302\u1DC3\u00AC1",
                      "OBS\u05B2\u20BD2", "OBS\u20BD\uFE232", "OBS\u20BD2",
                      "OBS\u20D2\u27143", "OBS\u2714\u04873", "OBS\u27143",
                      "OBS\u064E\u21D24", "OBS\u21D2\u05B2\u064E4", "OBS\u21D24"};
        String[] cur = {"U\u05B2\u00ACSD", "U\u00AC\u064ESD", "U\u0302\u00ACSD",
                        "U\u05B2\u20BDSD", "U\u20BD\uFE23SD", "U\u20BDSD",
                        "U\u20D2\u2714SD", "U\u2714\u0487SD", "U\u2714SD",
                        "U\u064E\u21D2SD", "U\u21D2\u05B2SD", "U\u21D2SD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS\u00AC1", new LocalFee(new BigDecimal("3.00"), "U\u00ACSD"),
                "OBS\u20BD2", new LocalFee(new BigDecimal("3.00"), "U\u20BDSD"),
                "OBS\u27143", new LocalFee(new BigDecimal("3.00"), "U\u2714SD"),
                "OBS\u21D24", new LocalFee(new BigDecimal("3.00"), "U\u21D2SD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(4, r.ordersCompared(), "符号贴记号吸收后只对照四单");
        assertEquals(4, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(4, look.size(), "查口每单只收归一单号一次");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void markAbsorbedUnusedCombos() {
        // Deep96 验全表多为 05B0 两序；QA186 交叉未用码点、
        // 双/三记号串、记号夹真双符号、边缘两序、币种两侧。
        assertEquals("OBS\u20BF1", LingxingOmsClient.normalizeIdentity("OBS\u20BF\u05B21"));
        assertEquals("OBS\u20BA1", LingxingOmsClient.normalizeIdentity("OBS\u064E\u20BA1"));
        assertEquals("OBS\u22111", LingxingOmsClient.normalizeIdentity("OBS\u0302\u22111"));
        assertEquals("OBS\u221A1", LingxingOmsClient.normalizeIdentity("OBS\u221A\u1DC31"));
        assertEquals("OBS\u221E1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u064E\u221E1"));
        assertEquals("OBS\u22481", LingxingOmsClient.normalizeIdentity("OBS\u2248\uFE23\u20D21"));
        assertEquals("OBS\u22601", LingxingOmsClient.normalizeIdentity("OBS\u0487\u22601"));
        assertEquals("OBS\u22641", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u22641"));
        assertEquals("OBS\u22651", LingxingOmsClient.normalizeIdentity("OBS\u2265\u064E1"));
        assertEquals("OBS\u27171", LingxingOmsClient.normalizeIdentity("OBS\u0302\u27171"));
        assertEquals("OBS\u26651", LingxingOmsClient.normalizeIdentity("OBS\u2665\u1DC31"));
        assertEquals("OBS\u26601", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u26601"));
        assertEquals("OBS\u26631", LingxingOmsClient.normalizeIdentity("OBS\u2663\uFE231"));
        assertEquals("OBS\u26661", LingxingOmsClient.normalizeIdentity("OBS\u20D2\u26661"));
        assertEquals("OBS\u266A1", LingxingOmsClient.normalizeIdentity("OBS\u266A\u04871"));
        assertEquals("OBS\u21911", LingxingOmsClient.normalizeIdentity("OBS\u064E\u21911"));
        assertEquals("OBS\u21931", LingxingOmsClient.normalizeIdentity("OBS\u2193\u05B21"));
        assertEquals("OBS\u21941", LingxingOmsClient.normalizeIdentity("OBS\u0302\u21941"));
        assertEquals("OBS\u20311", LingxingOmsClient.normalizeIdentity("OBS\u2031\u1DC31"));
        assertEquals("OBS\u20381", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u20381"));
        assertEquals("OBS\u203B1", LingxingOmsClient.normalizeIdentity("OBS\u203B\uFE231"));
        assertEquals("OBS\u212E1", LingxingOmsClient.normalizeIdentity("OBS\u20D2\u212E1"));
        // 全角 ￢￦ 记号后序/双记号串归一真形吸收
        assertEquals("OBS\u00AC1", LingxingOmsClient.normalizeIdentity("OBS\uFFE2\u05B2\u064E1"));
        assertEquals("OBS\u20A91", LingxingOmsClient.normalizeIdentity("OBS\u0302\u1DC3\uFFE61"));
        // 全角断线/间距克隆符未用码点组合：单连字符不生成空格形
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u064E\uFFE41"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\uFFE4\u0302\u1DC31"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u00AF\uFE231"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u20D2\u00B41"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u00B8\u04871"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u064E\uFFE31"));
        // 记号夹在真双符号之间：双符号保留、记号吸收
        assertEquals("OBS\u00A4\u00A41", LingxingOmsClient.normalizeIdentity("OBS\u00A4\u05B2\u00A41"));
        assertEquals("OBS\u20B9\u00AC1", LingxingOmsClient.normalizeIdentity("OBS\u20B9\u064E\u00AC1"));
        assertEquals("OBS\u2606\u27141", LingxingOmsClient.normalizeIdentity("OBS\u2606\u0302\u27141"));
        // 边缘记号贴符号两序统一，尾部同口径
        assertEquals("\u00ACOBS\u00AC1", LingxingOmsClient.normalizeIdentity("\u05B2\u00ACOBS\u00AC1"));
        assertEquals("\u20BDOBS\u20BD1", LingxingOmsClient.normalizeIdentity("\u20BD\u064EOBS\u20BD1"));
        assertEquals("OBS\u27141\u2714", LingxingOmsClient.normalizeIdentity("OBS\u27141\u2714\u1DC3"));
        assertEquals("OBS\u21D21\u21D2", LingxingOmsClient.normalizeIdentity("OBS\u21D21\u21D2\uFE23"));
        // 币种两侧符号族/全角/断线双记号同口径
        assertEquals("U\u00ACSD", LingxingFeeReconciliationService.normalizeCurrency("U\u00AC\u05B2\u064ESD"));
        assertEquals("U\u20BDSD", LingxingFeeReconciliationService.normalizeCurrency("U\u0302\u1DC3\u20BDSD"));
        assertEquals("U\u20A9SD", LingxingFeeReconciliationService.normalizeCurrency("U\uFFE6\uFE23SD"));
        assertEquals("U-SD", LingxingFeeReconciliationService.normalizeCurrency("U\uFFE4\u20D2SD"));
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B2\u203B9", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS\u203B9"));
        assertFalse(ex.get(0).contains("\u05B2"), "异常不含原组合记号");
        assertFalse(ex.get(0).contains("OBS-\u203B9"), "异常不含多连字符形");
    }

    @Test void genuineKeptAndNoCollision() {
        // 真双符号/混合连写保留不折叠（交叉 Deep96 未用组合）
        assertEquals("OBS\u00AC\u00AC1", LingxingOmsClient.normalizeIdentity("OBS\u00AC\u00AC1"));
        assertEquals("OBS\u20BD\u27141", LingxingOmsClient.normalizeIdentity("OBS\u20BD\u27141"));
        assertEquals("OBS\u2714\u27141", LingxingOmsClient.normalizeIdentity("OBS\u2714\u27141"));
        assertEquals("OBS\u21D2\u21D21", LingxingOmsClient.normalizeIdentity("OBS\u21D2\u21D21"));
        assertEquals("OBS\u203B\u203B1", LingxingOmsClient.normalizeIdentity("OBS\u203B\u203B1"));
        // 全角 ￦ 单独归一真形，与真单 OBS1 不互撞
        assertEquals("OBS\u20A91", LingxingOmsClient.normalizeIdentity("OBS\uFFE61"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
        // 内容字符交叉未用码点：记号贴其前仍生成单个 '-'
        assertEquals("OBS-a1", LingxingOmsClient.normalizeIdentity("OBS\u05B2\u00AA1"));
        assertEquals("OBS-u1", LingxingOmsClient.normalizeIdentity("OBS\u064E\u00B51"));
        assertEquals("OBS-21", LingxingOmsClient.normalizeIdentity("OBS\u0302\u00B21"));
        assertEquals("OBS-TM1", LingxingOmsClient.normalizeIdentity("OBS\u1DC3\u21221"));
        assertEquals("OBS-No1", LingxingOmsClient.normalizeIdentity("OBS\uFE23\u21161"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u00AC\u05B28","customerCode":"AS\u20BD\u064ED","currency":"U\u05B2\u00ACSD",
           "receiver":{"name":"Avi\u00AC\u05B2Li","address":"9 \u203BMain St"},
           "items":[{"sku":"SKU\uFFE6\u03021","qty":1,"productName":"gadget\u21D2\u05B2x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u00AC8", cmd.externalOrderNo(), "拉取层单号符号贴记号吸收");
        assertEquals("LINGXING:OBS\u00AC8", cmd.businessIdentityKey());
        assertEquals("AS\u20BDD", cmd.storeCode(), "拉取层客户码符号贴记号吸收、符号保留");
        assertEquals("SKU\u20A91", cmd.lines().get(0).externalSku(), "拉取层 SKU 全角货币符贴记号吸收");
        assertEquals("Avi\u00AC\u05B2Li", cmd.recipientName(), "自由文本姓名保留符号/记号原样");
        assertEquals("9 \u203BMain St", cmd.recipientAddress());
        assertEquals("gadget\u21D2\u05B2x", cmd.lines().get(0).declaredName());
    }
}
