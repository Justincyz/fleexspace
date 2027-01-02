// 文件说明：QA 第188轮黑盒核验深挖九十八轮 D-187-01 修复——
// 标点族按 Unicode 类别 P 类通则贴组合记号吸收、本身保留真形，
// 用 Deep98 未用组合交叉验证（未用记号码点 05B5/064C/0302/
// 1DC5/FE21/20D1/0489 跨段混排贴 U+2E0F/2E20/2E42/2E4A/
// 10EAD/1BC9F 两序与双记号串、其余 P 类未用码点两序、记号夹
// 真双标点、边缘两序、币种两侧、拉取层）；内容字符与不可见符
// 不纳入吸收、不互撞，自由文本保留。只经公开 API。
// 来源：qa/reports/QA核验报告-第187轮-深挖九十七轮黑盒.md。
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

class LingxingConnectorQa188Test {
    private static LingxingOmsClient.LingxingFee fee(String no, String amt, String cur) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT", new BigDecimal(amt), cur);
    }

    @Test void punctuationAggregateAsOneOrder() {
        String[] v = {"OBS\u05B5\u2E0F1", "OBS\u2E0F\u03021", "OBS\uFE21\u064C\u2E0F1", "OBS\u064C\u2E202", "OBS\u2E20\u1DC52", "OBS\u20D1\u0302\u2E202", "OBS\u0302\u2E423", "OBS\u2E42\uFE213", "OBS\u0489\u1DC5\u2E423", "OBS\u1DC5\u2E4A4", "OBS\u2E4A\u20D14", "OBS\u05B5\uFE21\u2E4A4", "OBS\uFE21\uD803\uDEAD5", "OBS\uD803\uDEAD\u04895", "OBS\u064C\u20D1\uD803\uDEAD5", "OBS\u20D1\uD82F\uDC9F6", "OBS\uD82F\uDC9F\u05B56", "OBS\u0302\u0489\uD82F\uDC9F6"};
        String[] cur = {"U\u05B5\u2E0FSD", "U\u2E0F\u0302SD", "U\uFE21\u2E0FSD", "U\u064C\u2E20SD", "U\u2E20\u1DC5SD", "U\u20D1\u2E20SD", "U\u0302\u2E42SD", "U\u2E42\uFE21SD", "U\u0489\u2E42SD", "U\u1DC5\u2E4ASD", "U\u2E4A\u20D1SD", "U\u05B5\u2E4ASD", "U\uFE21\uD803\uDEADSD", "U\uD803\uDEAD\u0489SD", "U\u064C\uD803\uDEADSD", "U\u20D1\uD82F\uDC9FSD", "U\uD82F\uDC9F\u05B5SD", "U\u0302\uD82F\uDC9FSD"};
        List<LingxingOmsClient.LingxingFee> fees = new ArrayList<>();
        for (int i = 0; i < v.length; i++) fees.add(fee(v[i], "1.00", cur[i]));
        List<String> ex = new ArrayList<>(), look = new ArrayList<>();
        Map<String, LocalFee> local = Map.of(
                "OBS\u2E0F1", new LocalFee(new BigDecimal("3.00"), "U\u2E0FSD"),
                "OBS\u2E202", new LocalFee(new BigDecimal("3.00"), "U\u2E20SD"),
                "OBS\u2E423", new LocalFee(new BigDecimal("3.00"), "U\u2E42SD"),
                "OBS\u2E4A4", new LocalFee(new BigDecimal("3.00"), "U\u2E4ASD"),
                "OBS\uD803\uDEAD5", new LocalFee(new BigDecimal("3.00"), "U\uD803\uDEADSD"),
                "OBS\uD82F\uDC9F6", new LocalFee(new BigDecimal("3.00"), "U\uD82F\uDC9FSD"));
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> { look.add(no);
                        return Optional.ofNullable(local.get(no)); }, ex::add);
        assertEquals(6, r.ordersCompared(), "标点贴记号吸收后只对照六单");
        assertEquals(6, r.matched());
        assertEquals(0, r.mismatched());
        assertEquals(6, look.size(), "查口每单只收归一单号一次");
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test void markAbsorbedUnusedCombos() {
        // Deep98 验全表多为 05B0 两序；QA188 交叉未用记号码点
        // 与未用 P 类码点（含补充平面 Pd/Po）两序。
        assertEquals("OBS\u2E0F1", LingxingOmsClient.normalizeIdentity("OBS\u05B5\u2E0F1"));
        assertEquals("OBS\u2E101", LingxingOmsClient.normalizeIdentity("OBS\u2E10\u064C1"));
        assertEquals("OBS\u2E111", LingxingOmsClient.normalizeIdentity("OBS\u0302\u2E111"));
        assertEquals("OBS\u2E121", LingxingOmsClient.normalizeIdentity("OBS\u2E12\u1DC51"));
        assertEquals("OBS\u2E131", LingxingOmsClient.normalizeIdentity("OBS\uFE21\u2E131"));
        assertEquals("OBS\u2E141", LingxingOmsClient.normalizeIdentity("OBS\u2E14\u20D11"));
        assertEquals("OBS\u2E151", LingxingOmsClient.normalizeIdentity("OBS\u0489\u2E151"));
        assertEquals("OBS\u2E161", LingxingOmsClient.normalizeIdentity("OBS\u2E16\u05B51"));
        assertEquals("OBS\u2E181", LingxingOmsClient.normalizeIdentity("OBS\u064C\u2E181"));
        assertEquals("OBS\u2E191", LingxingOmsClient.normalizeIdentity("OBS\u2E19\u03021"));
        assertEquals("OBS\u2E1B1", LingxingOmsClient.normalizeIdentity("OBS\u1DC5\u2E1B1"));
        assertEquals("OBS\u2E1E1", LingxingOmsClient.normalizeIdentity("OBS\u2E1E\uFE211"));
        assertEquals("OBS\u2E1F1", LingxingOmsClient.normalizeIdentity("OBS\u20D1\u2E1F1"));
        assertEquals("OBS\u2E201", LingxingOmsClient.normalizeIdentity("OBS\u2E20\u04891"));
        assertEquals("OBS\u2E211", LingxingOmsClient.normalizeIdentity("OBS\u05B5\u2E211"));
        assertEquals("OBS\u2E2A1", LingxingOmsClient.normalizeIdentity("OBS\u2E2A\u064C1"));
        assertEquals("OBS\u2E2B1", LingxingOmsClient.normalizeIdentity("OBS\u0302\u2E2B1"));
        assertEquals("OBS\u2E2C1", LingxingOmsClient.normalizeIdentity("OBS\u2E2C\u1DC51"));
        assertEquals("OBS\u2E2D1", LingxingOmsClient.normalizeIdentity("OBS\uFE21\u2E2D1"));
        assertEquals("OBS\u2E371", LingxingOmsClient.normalizeIdentity("OBS\u2E37\u20D11"));
        assertEquals("OBS\u2E3C1", LingxingOmsClient.normalizeIdentity("OBS\u0489\u2E3C1"));
        assertEquals("OBS\u2E3D1", LingxingOmsClient.normalizeIdentity("OBS\u2E3D\u05B51"));
        assertEquals("OBS\u2E3E1", LingxingOmsClient.normalizeIdentity("OBS\u064C\u2E3E1"));
        assertEquals("OBS\u2E3F1", LingxingOmsClient.normalizeIdentity("OBS\u2E3F\u03021"));
        assertEquals("OBS\u2E421", LingxingOmsClient.normalizeIdentity("OBS\u1DC5\u2E421"));
        assertEquals("OBS\u2E431", LingxingOmsClient.normalizeIdentity("OBS\u2E43\uFE211"));
        assertEquals("OBS\u2E441", LingxingOmsClient.normalizeIdentity("OBS\u20D1\u2E441"));
        assertEquals("OBS\u2E451", LingxingOmsClient.normalizeIdentity("OBS\u2E45\u04891"));
        assertEquals("OBS\u2E461", LingxingOmsClient.normalizeIdentity("OBS\u05B5\u2E461"));
        assertEquals("OBS\u2E471", LingxingOmsClient.normalizeIdentity("OBS\u2E47\u064C1"));
        assertEquals("OBS\u2E481", LingxingOmsClient.normalizeIdentity("OBS\u0302\u2E481"));
        assertEquals("OBS\u2E491", LingxingOmsClient.normalizeIdentity("OBS\u2E49\u1DC51"));
        assertEquals("OBS\u2E4A1", LingxingOmsClient.normalizeIdentity("OBS\uFE21\u2E4A1"));
        assertEquals("OBS\u2E4B1", LingxingOmsClient.normalizeIdentity("OBS\u2E4B\u20D11"));
        assertEquals("OBS\u2E4C1", LingxingOmsClient.normalizeIdentity("OBS\u0489\u2E4C1"));
        assertEquals("OBS\u2E4D1", LingxingOmsClient.normalizeIdentity("OBS\u2E4D\u05B51"));
        assertEquals("OBS\u2E4E1", LingxingOmsClient.normalizeIdentity("OBS\u064C\u2E4E1"));
        assertEquals("OBS\u2E4F1", LingxingOmsClient.normalizeIdentity("OBS\u2E4F\u03021"));
        assertEquals("OBS\uD803\uDEAD1", LingxingOmsClient.normalizeIdentity("OBS\u1DC5\uD803\uDEAD1"));
        assertEquals("OBS\uD800\uDF9F1", LingxingOmsClient.normalizeIdentity("OBS\uD800\uDF9F\uFE211"));
        assertEquals("OBS\uD809\uDC701", LingxingOmsClient.normalizeIdentity("OBS\u20D1\uD809\uDC701"));
        assertEquals("OBS\uD82F\uDC9F1", LingxingOmsClient.normalizeIdentity("OBS\uD82F\uDC9F\u04891"));
        // 记号夹在真双标点之间：双标点保留、记号吸收
        assertEquals("OBS\u2E0F\u2E0F1", LingxingOmsClient.normalizeIdentity("OBS\u2E0F\u05B5\u2E0F1"));
        assertEquals("OBS\u2E20\u2E421", LingxingOmsClient.normalizeIdentity("OBS\u2E20\u064C\u2E421"));
        assertEquals("OBS\u300A\u300B1", LingxingOmsClient.normalizeIdentity("OBS\u300A\u0302\u300B1"));
        // 边缘记号贴标点两序统一，尾部同口径
        assertEquals("\u2E0FOBS\u2E0F1", LingxingOmsClient.normalizeIdentity("\u05B5\u2E0FOBS\u2E0F1"));
        assertEquals("\u2E20OBS\u2E201", LingxingOmsClient.normalizeIdentity("\u2E20\u064COBS\u2E201"));
        assertEquals("OBS\u2E421\u2E42", LingxingOmsClient.normalizeIdentity("OBS\u2E421\u2E42\u1DC5"));
        assertEquals("OBS\u2E4A1\u2E4A", LingxingOmsClient.normalizeIdentity("OBS\u2E4A1\u2E4A\uFE21"));
        // 币种两侧标点族双记号同口径
        assertEquals("U\u2E0FSD", LingxingFeeReconciliationService.normalizeCurrency("U\u2E0F\u05B5\u064CSD"));
        assertEquals("U\u2E20SD", LingxingFeeReconciliationService.normalizeCurrency("U\u0302\u1DC5\u2E20SD"));
        assertEquals("U\uD803\uDEADSD", LingxingFeeReconciliationService.normalizeCurrency("U\uD803\uDEAD\uFE21SD"));
        assertEquals("U\uD82F\uDC9FSD", LingxingFeeReconciliationService.normalizeCurrency("U\u20D1\uD82F\uDC9FSD"));
    }

    @Test void diffSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var r = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B5\u2E0F9", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        ex::add);
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "差异只落一条干净异常");
        assertTrue(ex.get(0).contains("OBS\u2E0F9"));
        assertFalse(ex.get(0).contains("\u05B5"), "异常不含原组合记号");
        assertFalse(ex.get(0).contains("OBS-\u2E0F9"), "异常不含多连字符形");
    }

    @Test void genuineKeptAndNoCollision() {
        // 真双标点/混合连写保留不折叠（交叉 Deep98 未用组合）
        assertEquals("OBS\u2E0F\u2E0F1", LingxingOmsClient.normalizeIdentity("OBS\u2E0F\u2E0F1"));
        assertEquals("OBS\u2E20\u2E421", LingxingOmsClient.normalizeIdentity("OBS\u2E20\u2E421"));
        assertEquals("OBS\u300A\u300B1", LingxingOmsClient.normalizeIdentity("OBS\u300A\u300B1"));
        // 内容字符交叉未用码点：记号贴其前仍生成单个 '-' 不互撞
        assertEquals("OBS-C1", LingxingOmsClient.normalizeIdentity("OBS\u05B5\u24B81"));
        assertEquals("OBS-\u00B0F1", LingxingOmsClient.normalizeIdentity("OBS\u064C\u21091"));
        assertEquals("OBS-kg1", LingxingOmsClient.normalizeIdentity("OBS\u0302\u338F1"));
        assertEquals("OBS-a1", LingxingOmsClient.normalizeIdentity("OBS\u1DC5\u00AA1"));
        assertEquals("OBS-21", LingxingOmsClient.normalizeIdentity("OBS\uFE21\u00B21"));
        // 不可见符号 U+FFFC/U+2800 未用码点组合维持移除不吸收
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B5\uFFFC1"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u2800\u064C1"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
    }

    @Test void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u2E0F\u05B58","customerCode":"AS\u2E20\u064CD","currency":"U\u05B5\u2E0FSD",
           "receiver":{"name":"Avi\u2E0F\u05B5Li","address":"9 \u3010Main St"},
           "items":[{"sku":"SKU\u2E4A\u03021","qty":1,"productName":"gadget\u2E42\u05B5x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS\u2E0F8", cmd.externalOrderNo(), "拉取层单号标点贴记号吸收");
        assertEquals("LINGXING:OBS\u2E0F8", cmd.businessIdentityKey());
        assertEquals("AS\u2E20D", cmd.storeCode(), "拉取层客户码标点贴记号吸收、标点保留");
        assertEquals("SKU\u2E4A1", cmd.lines().get(0).externalSku(), "拉取层 SKU 标点贴记号吸收");
        assertEquals("Avi\u2E0F\u05B5Li", cmd.recipientName(), "自由文本姓名保留标点/记号原样");
        assertEquals("9 \u3010Main St", cmd.recipientAddress());
        assertEquals("gadget\u2E42\u05B5x", cmd.lines().get(0).declaredName());
    }
}
