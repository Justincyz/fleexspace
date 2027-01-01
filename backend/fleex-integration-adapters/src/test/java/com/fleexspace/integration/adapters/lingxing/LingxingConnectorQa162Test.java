// 文件说明：QA 第162轮黑盒核验深挖七十二轮 D-161-01 修复，
// 零宽字符族两侧同口径归一，只经公开 API。来源：QA161 报告 D-161-01。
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

/** QA162 黑盒：D-161-01 零宽字符族归一修复核验（只经公开 API）。 */
class LingxingConnectorQa162Test {

    private static final String ZWSP = "\u200B";
    private static final String ZWNJ = "\u200C";
    private static final String ZWJ = "\u200D";
    private static final String WJ = "\u2060";
    private static final String FW = "\u3000";

    private LingxingOmsClient.LingxingFee fee(String no, String amount, String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    private LingxingFeeReconciliationService svc() {
        return new LingxingFeeReconciliationService(new BigDecimal("0.01"));
    }

    @Test
    void allZeroWidthFamiliesAggregateAsOneOrder() {
        List<String> ex = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        var fees = List.of(
                fee(ZWSP + "OBS-1" + ZWNJ, "10.00", "USD"),
                fee(ZWJ + "OBS-1" + WJ, "2.50", "USD"),
                fee(FW + ZWSP + "OBS-1" + WJ + FW, "1.00", "USD"),
                fee("OBS-1", "0.50", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("14.00"), "USD"));
        var r = svc().reconcile(fees, no -> {
            lookedUp.add(no);
            return Optional.ofNullable(local.get(no));
        }, ex::add);
        assertEquals(List.of("OBS-1"), lookedUp, "查口只收到归一后单号一次（D-161-01）");
        assertEquals(1, r.ordersCompared());
        assertEquals(1, r.matched());
        assertEquals(0, r.mismatched());
        assertTrue(ex.isEmpty(), "不得拆单误报");
    }

    @Test
    void zeroWidthPaddedMismatchLandsSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee(ZWSP + "OBS-7" + WJ, "10.00", ZWNJ + "usd" + ZWJ),
                fee(WJ + "OBS-7", "1.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-7", new LocalFee(new BigDecimal("99.00"), ZWJ + "USD" + ZWSP));
        var r = svc().reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(1, r.ordersCompared());
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "聚合后只落一条差异异常");
        assertTrue(ex.get(0).contains("OBS-7"));
        assertFalse(ex.get(0).contains(ZWSP), "异常信息不带零宽字符");
        assertFalse(ex.get(0).contains(WJ), "异常信息不带词连接符");
    }

    @Test
    void zeroWidthOnlyCurrencyEitherSideTreatedAsMissing() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("OBS-3", "10.00", "USD"),
                fee("OBS-4", "5.00", ZWSP + WJ));
        Map<String, LocalFee> local = Map.of(
                "OBS-3", new LocalFee(new BigDecimal("10.00"), ZWNJ + ZWJ),
                "OBS-4", new LocalFee(new BigDecimal("5.00"), "USD"));
        var r = svc().reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(0, r.matched(), "纯零宽币种任一侧视同缺失");
        assertEquals(2, r.mismatched());
        assertEquals(2, ex.size());
    }

    @Test
    void feePageAndMapOrderStripZeroWidth() throws Exception {
        LingxingTransport transport = (url, headers, body) -> "{\"code\":0,\"data\":{\"records\":["
                + "{\"outboundOrderNo\":\"" + ZWSP + "OBS-1" + WJ + "\","
                + "\"referenceNo\":\"" + ZWNJ + ZWJ + "\","
                + "\"feeType\":\"" + ZWJ + "FREIGHT" + ZWNJ + "\",\"amount\":10.00,"
                + "\"currency\":\"" + WJ + "usd" + ZWSP + "\"},"
                + "{\"outboundOrderNo\":\"OBS-2\",\"amount\":1.00,"
                + "\"currency\":\"" + ZWSP + WJ + "\"},"
                + "{\"outboundOrderNo\":\"" + ZWNJ + ZWJ + "\",\"amount\":2.00,"
                + "\"currency\":\"USD\"}"
                + "]}}";
        List<LingxingOmsClient.RejectedOrder> ex = new ArrayList<>();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L, ex::add);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(1, page.fees().size(), "纯零宽币种/单号行明示拒绝");
        assertEquals(2, page.rejections().size());
        assertEquals(1, page.rejections().get(0).index());
        assertEquals(2, page.rejections().get(1).index());
        assertEquals(2, ex.size(), "拒绝行落异常队列");
        assertEquals("OBS-1", page.fees().get(0).outboundOrderNo());
        assertNull(page.fees().get(0).referenceNo(), "纯零宽文本归一 null");
        assertEquals("FREIGHT", page.fees().get(0).feeType());
        assertEquals("USD", page.fees().get(0).currency());

        var mapper = new ObjectMapper();
        var cmd = LingxingOmsClient.mapOrder(mapper.readTree(
                "{\"outboundOrderNo\":\"" + ZWSP + "OBS-1" + WJ + "\","
                        + "\"customerCode\":\"" + ZWNJ + "CUST-1" + ZWJ + "\","
                        + "\"items\":[{\"sku\":\"" + WJ + "SKU-1" + ZWSP + "\",\"qty\":1}]}"));
        assertEquals("LINGXING:OBS-1", cmd.businessIdentityKey());
        assertEquals("CUST-1", cmd.storeCode());
        assertEquals("SKU-1", cmd.lines().get(0).externalSku());
    }
}
