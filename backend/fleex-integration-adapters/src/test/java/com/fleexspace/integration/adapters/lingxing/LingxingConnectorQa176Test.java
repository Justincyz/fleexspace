// 文件说明：QA 第176轮黑盒核验深挖八十六轮 D-175-01 修复——
// 修饰字母/声调符号与间距克隆符分隔符族归一，用 Deep86 未用
// 组合交叉验证；真引号与自由文本保留原样。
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

class LingxingConnectorQa176Test {
    private static LingxingOmsClient.LingxingFee fee(String no,String amt,String cur){
        return new LingxingOmsClient.LingxingFee(no,null,"FREIGHT",new BigDecimal(amt),cur);
    }
    @Test void mixedVariantsAggregate(){
        // Deep86 聚合用了全部 28 类；QA176 混排子集（含 5 间距克隆符
        // 与双 prime/三角冒号）聚合一单，查口只收归一单号一次。
        String[] v={"OBS\u02BA1","OBS\u02C01","OBS\u02C61","OBS\u02D01","OBS\u02D61",
                    "OBS\u02D81","OBS\u02D91","OBS\u02DA1","OBS\u02DB1","OBS\u02DC1"};
        List<LingxingOmsClient.LingxingFee> fees=new ArrayList<>();
        for(String s:v) fees.add(fee(s,"1.00","USD"));
        List<String> ex=new ArrayList<>(),look=new ArrayList<>();
        Map<String,LocalFee> local=Map.of("OBS-1",new LocalFee(new BigDecimal("10.00"),"USD"));
        var r=new LingxingFeeReconciliationService(new BigDecimal("0.01"))
            .reconcile(fees,no->{look.add(no);return Optional.ofNullable(local.get(no));},ex::add);
        assertEquals(1,r.ordersCompared());assertEquals(1,r.matched());assertEquals(0,r.mismatched());
        assertEquals(List.of("OBS-1"),look);assertTrue(ex.isEmpty());
    }
    @Test void diffSingleCleanException(){
        List<String> ex=new ArrayList<>();
        var r=new LingxingFeeReconciliationService(new BigDecimal("0.01"))
            .reconcile(List.of(fee("OBS\u02DC9","5.00","USD")),
              no->Optional.of(new LocalFee(new BigDecimal("4.00"),"USD")),ex::add);
        assertEquals(1,r.mismatched());assertEquals(1,ex.size());
        assertTrue(ex.get(0).contains("OBS-9"));assertFalse(ex.get(0).contains("\u02DC"));
        assertFalse(ex.get(0).contains("OBS 9"));
    }
    @Test void currencyBothSides(){
        // 本地侧币种间距克隆符/修饰字母与领星侧同口径归一（两侧对称）。
        assertEquals("U-D",LingxingFeeReconciliationService.normalizeCurrency("U\u02D8D"));
        assertEquals("U-D",LingxingFeeReconciliationService.normalizeCurrency("U\u02C2D"));
        assertEquals("OBS-1",LingxingOmsClient.normalizeIdentity("OBS\u02D91"));
        assertEquals("OBS-1",LingxingOmsClient.normalizeIdentity("OBS\u02DB1"));
    }
    @Test void pullLayerAndFreeText()throws Exception{
        var node=new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS\u02D87","customerCode":"A\u02C7D","currency":"USD",
           "receiver":{"name":"Chén Xiǎoyǔ","address":"9 \u02C4Oak\u02C5 Ave"},
           "items":[{"sku":"SKU\u02DA2","qty":1,"productName":"\u02D8gadget\u02DC \u02D0x\u02D1"}]}""");
        var cmd=LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-7",cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-7",cmd.businessIdentityKey());
        assertEquals("A-D",cmd.storeCode());
        assertEquals("SKU-2",cmd.lines().get(0).externalSku());
        assertEquals("Chén Xiǎoyǔ",cmd.recipientName());
        assertEquals("9 \u02C4Oak\u02C5 Ave",cmd.recipientAddress());
        assertEquals("\u02D8gadget\u02DC \u02D0x\u02D1",cmd.lines().get(0).declaredName());
    }
    @Test void genuineKept(){
        assertEquals("OBS'1",LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
