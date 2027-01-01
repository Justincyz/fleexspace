// 文件说明：QA 第173轮黑盒核验深挖八十三轮 D-172-01 修复——
// 斜线/反斜线/冒号分隔符变体与傈僳/加拿大同形字归一，用 Deep83
// 未用组合交叉验证；真形与自由文本保留原样。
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

class LingxingConnectorQa173Test {
    private static LingxingOmsClient.LingxingFee fee(String no,String amt,String cur){
        return new LingxingOmsClient.LingxingFee(no,null,"FREIGHT",new BigDecimal(amt),cur);
    }
    @Test void mixedVariantsAggregate(){
        String[] v={"OᗷS／1","OBS＼1","ꓮBS：1","OBS﹕1","OᗷS⧸1"};
        List<LingxingOmsClient.LingxingFee> fees=new ArrayList<>();
        for(String s:v) fees.add(fee(s,"2.00","USD"));
        List<String> ex=new ArrayList<>(),look=new ArrayList<>();
        Map<String,LocalFee> local=Map.of("OBS-1",new LocalFee(new BigDecimal("10.00"),"USD"));
        // note ꓮBS-1 normalizes ABS-1 not OBS-1; adjust: use only OBS variants
        fees.set(2,fee("OBS：1","2.00","USD"));
        var r=new LingxingFeeReconciliationService(new BigDecimal("0.01"))
            .reconcile(fees,no->{look.add(no);return Optional.ofNullable(local.get(no));},ex::add);
        assertEquals(1,r.ordersCompared());assertEquals(1,r.matched());
        assertEquals(List.of("OBS-1"),look);assertTrue(ex.isEmpty());
    }
    @Test void diffSingleCleanException(){
        List<String> ex=new ArrayList<>();
        var r=new LingxingFeeReconciliationService(new BigDecimal("0.01"))
            .reconcile(List.of(fee("OᗷS／9","5.00","USD")),
              no->Optional.of(new LocalFee(new BigDecimal("4.00"),"USD")),ex::add);
        assertEquals(1,r.mismatched());assertEquals(1,ex.size());
        assertTrue(ex.get(0).contains("OBS-9"));assertFalse(ex.get(0).contains("ᗷ"));
    }
    @Test void currencyBothSides(){
        assertEquals("USD",LingxingFeeReconciliationService.normalizeCurrency("UᏚD"));
        assertEquals("YBA",LingxingOmsClient.normalizeIdentity("ꓬᗷꓮ"));
    }
    @Test void pullLayerAndFreeText()throws Exception{
        var node=new ObjectMapper().readTree("""
          {"outboundOrderNo":"OᗷS＼7","customerCode":"ꓬSD","currency":"USD",
           "receiver":{"name":"ꓬhn","address":"1／Main"},
           "items":[{"sku":"ꓮKU﹕2","qty":1,"productName":"ꓬ gadget"}]}""");
        var cmd=LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-7",cmd.externalOrderNo());
        assertEquals("YSD",cmd.storeCode());
        assertEquals("AKU-2",cmd.lines().get(0).externalSku());
        assertEquals("ꓬhn",cmd.recipientName());
        assertEquals("1／Main",cmd.recipientAddress());
    }
    @Test void genuineKept(){
        assertEquals("OBS/1",LingxingOmsClient.normalizeIdentity("OBS/1"));
        assertEquals("OBS:1",LingxingOmsClient.normalizeIdentity("OBS:1"));
        assertEquals("꓿-2",LingxingOmsClient.normalizeIdentity("꓿-2"));
    }
}
