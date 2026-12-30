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

/** QA160 黑盒：D-159-01 单号 trim 归一修复核验（只经公开 API）。 */
class LingxingConnectorQa160Test {

    private LingxingOmsClient.LingxingFee fee(String no, String amount) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                amount == null ? null : new BigDecimal(amount), "USD");
    }

    private LingxingFeeReconciliationService svc() {
        return new LingxingFeeReconciliationService(new BigDecimal("0.01"));
    }

    @Test
    void tabAndNewlinePaddedOrderNosAggregate() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("\tOBS-1\n", "10.00"), fee(" OBS-1 ", "2.50"),
                fee("OBS-2", "8.00"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("12.50"), "USD"),
                "OBS-2", new LocalFee(new BigDecimal("8.00"), "USD"));
        var r = svc().reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(2, r.ordersCompared(), "制表/换行/空格填充同单只对照一单（D-159-01）");
        assertEquals(2, r.matched());
        assertEquals(0, r.mismatched());
        assertTrue(ex.isEmpty(), "不得误报差异异常");
    }

    @Test
    void paddedOrderMismatchLandsSingleExceptionWithTrimmedNo() {
        List<String> ex = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        var fees = List.of(fee("  OBS-7 ", "10.00"), fee("\tOBS-7", "1.00"));
        Map<String, LocalFee> local = Map.of(
                "OBS-7", new LocalFee(new BigDecimal("99.00"), "USD"));
        var r = svc().reconcile(fees, no -> {
            lookedUp.add(no);
            return Optional.ofNullable(local.get(no));
        }, ex::add);
        assertEquals(List.of("OBS-7"), lookedUp, "查口只收到 trim 后单号一次");
        assertEquals(1, r.ordersCompared());
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "同单填充行聚合后只落一条差异异常");
        assertTrue(ex.get(0).contains("OBS-7"));
        assertFalse(ex.get(0).contains("  OBS-7"), "异常信息不用填充单号");
    }

    @Test
    void feePageBlankTextFieldsNormalizeToNullAndReject() {
        LingxingTransport transport = (url, headers, body) -> """
                {"code":0,"data":{"records":[
                  {"outboundOrderNo":" OBS-1 ","referenceNo":"  ",
                   "feeType":" FREIGHT ","amount":10.00,"currency":" usd "},
                  {"outboundOrderNo":"   ","referenceNo":" REF-2 ",
                   "feeType":"FREIGHT","amount":1.00,"currency":"USD"}
                ]}}""";
        List<LingxingOmsClient.RejectedOrder> ex = new ArrayList<>();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L, ex::add);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(1, page.fees().size(), "单号纯空白行明示拒绝不入对照");
        assertEquals("OBS-1", page.fees().get(0).outboundOrderNo());
        assertNull(page.fees().get(0).referenceNo(), "空白文本字段归一 null");
        assertEquals("FREIGHT", page.fees().get(0).feeType());
        assertEquals(1, page.rejections().size());
        assertEquals(1, page.rejections().get(0).index(), "拒绝索引指向原报文行");
        assertEquals(1, ex.size(), "拒绝行落异常队列");
    }

    @Test
    void mapOrderTrimsAllTextFields() throws Exception {
        var mapper = new ObjectMapper();
        var cmd = LingxingOmsClient.mapOrder(mapper.readTree("""
                {"outboundOrderNo":" OBS-1 ","referenceNo":" REF-1 ",
                 "customerCode":" CUST-1 ","warehouseCode":" WH-1 ",
                 "channelCode":" CH-1 ","currency":" usd ",
                 "items":[{"sku":" SKU-1 ","qty":2,"productName":" 货品 "}],
                 "receiver":{"name":" 张三 ","country":" US ","state":" CA ",
                            "city":" LA ","address":" Main St ","zipCode":" 90001 "}}"""));
        assertEquals("OBS-1", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-1", cmd.businessIdentityKey());
        assertEquals("REF-1", cmd.platformOrderNo());
        assertEquals("CUST-1", cmd.storeCode());
        assertEquals("WH-1", cmd.externalWarehouseCode());
        assertEquals(1, cmd.lines().size());
        assertEquals("SKU-1", cmd.lines().get(0).externalSku(), "行 SKU trim 后入池不串货");
    }
}
