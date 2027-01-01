// 文件说明：QA 第174轮黑盒核验深挖八十四轮 D-173-01 修复——
// 弯引号/撇号分隔符族归一，用 Deep84 未用组合交叉验证；
// 真引号与自由文本保留原样。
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

class LingxingConnectorQa174Test {
    private static LingxingOmsClient.LingxingFee fee(String no,String amt,String cur){
        return new LingxingOmsClient.LingxingFee(no,null,"FREIGHT",new BigDecimal(amt),cur);
    }
    @Test void mixedVariantsAggregate(){
        String[] v={"OBS‛1","OBS‟1","OBSʹ1","OBSʻ1","OBSʽ1","OBS′1","OBS‵1","OBS‹1","OBS›1","OBS«1","OBS»1","OBS『1","OBS』1","OBS❛1","OBS❞1","OBS″1","OBS‶1","OBS｢1"};
        List<LingxingOmsClient.LingxingFee> fees=new ArrayList<>();
        for(String s:v) fees.add(fee(s,"1.00","USD"));
        List<String> ex=new ArrayList<>(),look=new ArrayList<>();
        Map<String,LocalFee> local=Map.of("OBS-1",new LocalFee(new BigDecimal("18.00"),"USD"));
        var r=new LingxingFeeReconciliationService(new BigDecimal("0.01"))
            .reconcile(fees,no->{look.add(no);return Optional.ofNullable(local.get(no));},ex::add);
        assertEquals(1,r.ordersCompared());assertEquals(1,r.matched());assertEquals(0,r.mismatched());
        assertEquals(List.of("OBS-1"),look);assertTrue(ex.isEmpty());
    }
    @Test void diffSingleCleanException(){
        List<String> ex=new ArrayList<>();
        var r=new LingxingFeeReconciliationService(new BigDecimal("0.01"))
            .reconcile(List.of(fee("OBS❝9","5.00","USD")),
              no->Optional.of(new LocalFee(new BigDecimal("4.00"),"USD")),ex::add);
        assertEquals(1,r.mismatched());assertEquals(1,ex.size());
        assertTrue(ex.get(0).contains("OBS-9"));assertFalse(ex.get(0).contains("❝"));
    }
    @Test void currencyBothSides(){
        assertEquals("USD",LingxingFeeReconciliationService.normalizeCurrency("UᏚD"));
        assertEquals("U-D",LingxingOmsClient.normalizeIdentity("U‚D"));
        assertEquals("OBS-1",LingxingOmsClient.normalizeIdentity("OBS″1"));
    }
    @Test void pullLayerAndFreeText()throws Exception{
        var node=new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS«7","customerCode":"A»D","currency":"USD",
           "receiver":{"name":"Mary O‘Neil","address":"1『Main』"},
           "items":[{"sku":"SKU′2","qty":1,"productName":"❛gadget❜"}]}""");
        var cmd=LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-7",cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-7",cmd.businessIdentityKey());
        assertEquals("A-D",cmd.storeCode());
        assertEquals("SKU-2",cmd.lines().get(0).externalSku());
        assertEquals("Mary O‘Neil",cmd.recipientName());
        assertEquals("1『Main』",cmd.recipientAddress());
        assertEquals("❛gadget❜",cmd.lines().get(0).declaredName());
    }
    @Test void genuineKept(){
        assertEquals("OBS'1",LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
