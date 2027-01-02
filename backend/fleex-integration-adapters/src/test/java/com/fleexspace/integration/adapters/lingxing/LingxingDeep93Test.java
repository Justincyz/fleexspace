// 文件说明：深挖九十三轮回归测试，验证 QA182 缺陷 D-182-01 修复——
// 半角片假名中点 U+FF65 与希腊 ano teleia U+0387 经 NFKC 分解后
// 才命中分隔符口径，组合记号贴其前后时吸收判定漏判多生成一个
// '-' 拆单；并裁定逗号族（真逗号/全角逗号/顿号/句号等）纳入
// 分隔符族吸收口径、本身保留原样。自由文本保留原样。
// 来源：qa/reports/QA核验报告-第182轮-深挖九十二轮黑盒.md。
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
 * 深挖九十三轮：QA182 缺陷 D-182-01 修复。
 * 半角片假名中点 U+FF65（NFKC→U+30FB）与希腊 ano teleia
 * U+0387（NFKC→U+00B7）单独作分隔符归一 '-'，但组合记号贴
 * 其前时吸收判定看原码点未命中、多生成一个 '-'
 * （OBS\u05B0\uFF651 / OBS\u05B0\u03871 均→OBS--1），与单
 * 分隔符写法拆单；同族中点 U+00B7/U+30FB/U+2027/U+16EB–16ED
 * 贴记号均正确吸收。裁定：NFKC 分解后命中分隔符口径者
 * （含小连字符 U+FE63）吸收判定按分解前原码点一并覆盖。
 * 逗号族裁定：真逗号/顿号/句号为合法单号字符保留原样
 * （与真句点/分号/冒号同口径），但纳入分隔符族吸收口径——
 * 记号贴逗号族（, / ，U+FF0C / 、U+3001 / ､U+FF64 /
 * ﹐U+FE50 / ﹑U+FE51 / 。U+3002 / ｡U+FF61）前后整串吸收
 * 不另生成 '-'，不再生成 OBS-,1 类形；全角/半角/小形经
 * NFKC 归一真形（，→,、､→、、﹐→,、﹑→、、｡→。）。
 * 真双逗号保留不折叠；自由文本保留原样。
 */
class LingxingDeep93Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount,
                                                     String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    @Test
    void markAdjacentMiddleDotVariantsAggregateAsOneOrder() {
        // QA182 探针：记号贴 FF65/0387 两序与单分隔符/真单同单聚合
        List<LingxingOmsClient.LingxingFee> fees = List.of(
                fee("OBS\u05B0\uFF651", "1.00", "U\u05B0\uFF65SD"),
                fee("OBS\uFF65\u05B01", "1.00", "U\uFF65\u05B0SD"),
                fee("OBS\u05B0\u03871", "1.00", "U\u05B0\u0387SD"),
                fee("OBS\u0387\u05B01", "1.00", "U\u0387\u05B0SD"),
                fee("OBS\uFF651", "1.00", "U\uFF65SD"),
                fee("OBS-1", "1.00", "U-SD"));
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("6.00"), "U-SD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.ofNullable(local.get(no));
                }, exceptions::add);
        assertEquals(1, result.ordersCompared(), "中点贴记号吸收后只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertEquals(List.of("OBS-1"), lookedUp, "查口只收归一单号一次，不带双连字符");
        assertTrue(exceptions.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void markAbsorbedByMiddleDotAndCommaFamily() {
        // 中点变体两序吸收、双记号串同口径，币种两侧对称
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFF651"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\uFF65\u05B01"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u03871"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u0387\u05B01"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u0652\uFF651"));
        assertEquals("U-SD", LingxingFeeReconciliationService.normalizeCurrency("U\u05B0\u0387SD"));
        // 小连字符 U+FE63 经 NFKC 归一真连字符，吸收判定同覆盖
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFE631"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\uFE63\u05B01"));
        // 逗号族裁定：纳入吸收口径、本身保留（全角/半角/小形归一真形）
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS\u05B0,1"));
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS,\u05B01"));
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFF0C1"));
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS\uFF0C\u05B01"));
        assertEquals("OBS\u30011", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u30011"));
        assertEquals("OBS\u30011", LingxingOmsClient.normalizeIdentity("OBS\u3001\u05B01"));
        assertEquals("OBS\u30011", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFF641"));
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFE501"));
        assertEquals("OBS\u30011", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFE511"));
        assertEquals("OBS\u30021", LingxingOmsClient.normalizeIdentity("OBS\u05B0\u30021"));
        assertEquals("OBS\u30021", LingxingOmsClient.normalizeIdentity("OBS\u3002\u05B01"));
        assertEquals("OBS\u30021", LingxingOmsClient.normalizeIdentity("OBS\u05B0\uFF611"));
        // 币种侧逗号族同口径
        assertEquals("U,SD", LingxingFeeReconciliationService.normalizeCurrency("U\u05B0,SD"));
    }

    @Test
    void diffSingleCleanException() {
        List<String> exceptions = new ArrayList<>();
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(List.of(fee("OBS\u05B0\uFF659", "5.00", "USD")),
                        no -> Optional.of(new LocalFee(new BigDecimal("4.00"), "USD")),
                        exceptions::add);
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size(), "差异只落一条干净异常");
        assertTrue(exceptions.get(0).contains("OBS-9"));
        assertFalse(exceptions.get(0).contains("\u05B0"), "异常不含原组合记号");
        assertFalse(exceptions.get(0).contains("OBS--9"), "异常不含双连字符形");
    }

    @Test
    void genuineCommaFamilyKeptAndNoCollision() {
        // 真逗号/顿号/句号保留原样，真双逗号不折叠
        assertEquals("OBS,1", LingxingOmsClient.normalizeIdentity("OBS,1"));
        assertEquals("OBS,,1", LingxingOmsClient.normalizeIdentity("OBS,,1"));
        assertEquals("OBS\u30011", LingxingOmsClient.normalizeIdentity("OBS\u30011"));
        assertEquals("OBS\u30021", LingxingOmsClient.normalizeIdentity("OBS\u30021"));
        // 中点变体单独归一 '-'，与真单 OBS1 不互撞
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\uFF651"));
        assertEquals("OBS-1", LingxingOmsClient.normalizeIdentity("OBS\u03871"));
        assertEquals("OBS1", LingxingOmsClient.normalizeIdentity("OBS1"));
    }

    @Test
    void pullLayerAndFreeText() throws Exception {
        var node = new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u05B0\uFF658","customerCode":"AS\u05B0,D","currency":"USD",
           "receiver":{"name":"Avi\uFF65\u05B0Li","address":"9 \u0387Main St"},
           "items":[{"sku":"SKU\u05B0\u30011","qty":1,"productName":"gadget\uFF65\u05B0x"}]}""");
        var cmd = LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-8", cmd.externalOrderNo(), "拉取层单号记号贴半角中点吸收");
        assertEquals("LINGXING:OBS-8", cmd.businessIdentityKey());
        assertEquals("AS,D", cmd.storeCode(), "拉取层客户码记号贴逗号吸收、逗号保留");
        assertEquals("SKU\u30011", cmd.lines().get(0).externalSku(), "拉取层 SKU 记号贴顿号吸收");
        assertEquals("Avi\uFF65\u05B0Li", cmd.recipientName(), "自由文本姓名保留中点/记号原样");
        assertEquals("9 \u0387Main St", cmd.recipientAddress());
        assertEquals("gadget\uFF65\u05B0x", cmd.lines().get(0).declaredName());
    }
}
