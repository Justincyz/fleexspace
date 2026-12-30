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
 * 深挖七十轮：QA159 缺陷 D-159-01 修复。
 * 出库单号 trim 归一后再聚合/查口（与币种同口径）：
 * 同单「 OBS-1 」与「OBS-1」不得拆成两单双双误报差异；
 * 拉取层 text() 同口径 trim，带空格单号不直达对照层/订单池。
 */
class LingxingDeep70Test {

    private static LingxingOmsClient.LingxingFee fee(String no, String amount) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), "USD");
    }

    @Test
    void paddedAndCleanOrderNoAggregateAsOneOrder() {
        List<String> exceptions = new ArrayList<>();
        var fees = List.of(fee(" OBS-1 ", "10.00"), fee("OBS-1", "2.50"));
        Map<String, LocalFee> local = Map.of("OBS-1",
                new LocalFee(new BigDecimal("12.50"), "USD"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> Optional.ofNullable(local.get(no)), exceptions::add);
        assertEquals(1, result.ordersCompared(), "trim 后同单只对照一单");
        assertEquals(1, result.matched());
        assertEquals(0, result.mismatched());
        assertTrue(exceptions.isEmpty(), "不得双双误报差异异常");
    }

    @Test
    void lookupAndExceptionUseTrimmedOrderNo() {
        List<String> exceptions = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        var fees = List.of(fee("  OBS-9  ", "10.00"));
        var result = new LingxingFeeReconciliationService(new BigDecimal("0.01"))
                .reconcile(fees, no -> {
                    lookedUp.add(no);
                    return Optional.empty();
                }, exceptions::add);
        assertEquals(List.of("OBS-9"), lookedUp, "查口收到 trim 后单号");
        assertEquals(1, result.mismatched());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("单 OBS-9 "), "异常信息用 trim 后单号");
    }

    @Test
    void feePageTrimsTextFields() {
        LingxingTransport transport = (url, headers, body) -> """
                {"code":0,"data":{"records":[
                  {"outboundOrderNo":" OBS-1 ","referenceNo":" REF-1 ",
                   "feeType":" FREIGHT ","amount":10.00,"currency":" usd "}
                ]}}""";
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L, null);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(1, page.fees().size());
        assertEquals("OBS-1", page.fees().get(0).outboundOrderNo());
        assertEquals("REF-1", page.fees().get(0).referenceNo());
        assertEquals("FREIGHT", page.fees().get(0).feeType());
        assertEquals("USD", page.fees().get(0).currency());
    }

    @Test
    void mapOrderIdentityUsesTrimmedNumbers() throws Exception {
        var mapper = new ObjectMapper();
        var cmd = LingxingOmsClient.mapOrder(mapper.readTree(
                "{\"outboundOrderNo\":\" OBS-1 \",\"referenceNo\":\" REF-1 \"}"));
        assertEquals("OBS-1", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-1", cmd.businessIdentityKey());
        assertEquals("REF-1", cmd.platformOrderNo());

        var fallback = LingxingOmsClient.mapOrder(mapper.readTree(
                "{\"outboundOrderNo\":\"  \",\"referenceNo\":\" REF-2 \"}"));
        assertEquals("LINGXING:REF-2", fallback.businessIdentityKey(),
                "出库单号空白回落参考单号且 trim");
    }
}
