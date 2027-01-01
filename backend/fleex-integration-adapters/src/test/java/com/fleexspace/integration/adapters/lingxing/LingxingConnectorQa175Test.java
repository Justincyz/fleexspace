// 文件说明：QA 第175轮黑盒核验深挖八十五轮 D-174-01 修复——
// 重音/声调修饰符、装饰引号、三重/四重 prime 分隔符族归一，
// 用 Deep85 未用组合交叉验证；真引号与自由文本保留原样。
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

class LingxingConnectorQa175Test {
    private static LingxingOmsClient.LingxingFee fee(String no,String amt,String cur){
        return new LingxingOmsClient.LingxingFee(no,null,"FREIGHT",new BigDecimal(amt),cur);
    }
    @Test void mixedVariantsAggregate(){
        // Deep85 聚合只用了 8 修饰符/装饰引号写法；QA175 十写法混排
        // （含三重/四重 prime）聚合一单，查口只收归一单号一次。
        String[] v={"OBSˈ1","OBSˊ1","OBSˋ1","OBS˝1","OBSˉ1","OBS˴1","OBS❟1","OBS❠1","OBS‴1","OBS⁗1"};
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
            .reconcile(List.of(fee("OBS⁗9","5.00","USD")),
              no->Optional.of(new LocalFee(new BigDecimal("4.00"),"USD")),ex::add);
        assertEquals(1,r.mismatched());assertEquals(1,ex.size());
        assertTrue(ex.get(0).contains("OBS-9"));assertFalse(ex.get(0).contains("⁗"));
    }
    @Test void currencyBothSides(){
        // 本地侧币种修饰符与领星侧同口径归一（两侧对称）。
        assertEquals("U-D",LingxingFeeReconciliationService.normalizeCurrency("U˝D"));
        assertEquals("U-D",LingxingFeeReconciliationService.normalizeCurrency("U❟D"));
        assertEquals("OBS-1",LingxingOmsClient.normalizeIdentity("OBS‴1"));
        assertEquals("OBS-1",LingxingOmsClient.normalizeIdentity("OBS⁗1"));
    }
    @Test void pullLayerAndFreeText()throws Exception{
        var node=new ObjectMapper().readTree("""
          {"outboundOrderNo":"OBS❟7","customerCode":"A˴D","currency":"USD",
           "receiver":{"name":"Wáng Xiǎomíng","address":"9 ˊOakˋ Ave"},
           "items":[{"sku":"SKU⁗2","qty":1,"productName":"❟gadget❠ ˝x˝"}]}""");
        var cmd=LingxingOmsClient.mapOrder(node);
        assertEquals("OBS-7",cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-7",cmd.businessIdentityKey());
        assertEquals("A-D",cmd.storeCode());
        assertEquals("SKU-2",cmd.lines().get(0).externalSku());
        assertEquals("Wáng Xiǎomíng",cmd.recipientName());
        assertEquals("9 ˊOakˋ Ave",cmd.recipientAddress());
        assertEquals("❟gadget❠ ˝x˝",cmd.lines().get(0).declaredName());
    }
    @Test void genuineKept(){
        assertEquals("OBS'1",LingxingOmsClient.normalizeIdentity("OBS'1"));
        assertEquals("OBS\"1",LingxingOmsClient.normalizeIdentity("OBS\"1"));
        assertEquals("OBS`1",LingxingOmsClient.normalizeIdentity("OBS`1"));
    }
}
