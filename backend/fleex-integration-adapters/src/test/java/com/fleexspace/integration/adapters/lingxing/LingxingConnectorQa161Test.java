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

/** QA161 黑盒：D-160-01 Unicode 空白归一修复核验（只经公开 API）。 */
class LingxingConnectorQa161Test {

    private static final String FW = "\u3000";      // 全角空格
    private static final String NBSP = "\u00A0";    // 不换行空格
    private static final String FIGURE = "\u2007";  // 数字空格
    private static final String NNBSP = "\u202F";   // 窄不换行空格
    private static final String BOM = "\uFEFF";     // BOM/零宽不换行空格
    private static final String THIN = "\u2009";    // 窄空格
    private static final String HAIR = "\u200A";    // 发丝空格

    private LingxingOmsClient.LingxingFee fee(String no, String amount, String currency) {
        return new LingxingOmsClient.LingxingFee(no, null, "FREIGHT",
                new BigDecimal(amount), currency);
    }

    private LingxingFeeReconciliationService svc() {
        return new LingxingFeeReconciliationService(new BigDecimal("0.01"));
    }

    @Test
    void allUnicodeSpaceFamiliesAggregateAsOneOrder() {
        List<String> ex = new ArrayList<>();
        List<String> lookedUp = new ArrayList<>();
        var fees = List.of(
                fee(FW + "OBS-1" + NBSP, "10.00", "USD"),
                fee(FIGURE + "OBS-1" + NNBSP, "2.50", "USD"),
                fee(BOM + "OBS-1" + BOM, "1.00", "USD"),
                fee(THIN + "OBS-1" + HAIR, "0.50", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-1", new LocalFee(new BigDecimal("14.00"), "USD"));
        var r = svc().reconcile(fees, no -> {
            lookedUp.add(no);
            return Optional.ofNullable(local.get(no));
        }, ex::add);
        assertEquals(List.of("OBS-1"), lookedUp, "查口只收到归一后单号一次（D-160-01）");
        assertEquals(1, r.ordersCompared(), "各 Unicode 空白族填充同单只对照一单");
        assertEquals(1, r.matched());
        assertEquals(0, r.mismatched());
        assertTrue(ex.isEmpty(), "不得拆单误报差异异常");
    }

    @Test
    void unicodePaddedMismatchLandsSingleCleanException() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee(FW + "OBS-7" + FW, "10.00", NBSP + "usd" + FIGURE),
                fee(BOM + "OBS-7", "1.00", "USD"));
        Map<String, LocalFee> local = Map.of(
                "OBS-7", new LocalFee(new BigDecimal("99.00"), NNBSP + "USD" + FW));
        var r = svc().reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(1, r.ordersCompared());
        assertEquals(1, r.mismatched());
        assertEquals(1, ex.size(), "聚合后只落一条差异异常");
        assertTrue(ex.get(0).contains("OBS-7"));
        assertFalse(ex.get(0).contains(FW), "异常信息不带 Unicode 空白填充");
        assertFalse(ex.get(0).contains(BOM), "异常信息不带 BOM");
    }

    @Test
    void unicodeBlankOnlyLocalCurrencyTreatedAsMissing() {
        List<String> ex = new ArrayList<>();
        var fees = List.of(fee("OBS-3", "10.00", "USD"),
                fee("OBS-4", "5.00", FW + NBSP + BOM));
        Map<String, LocalFee> local = Map.of(
                "OBS-3", new LocalFee(new BigDecimal("10.00"), FIGURE + NNBSP),
                "OBS-4", new LocalFee(new BigDecimal("5.00"), "USD"));
        var r = svc().reconcile(fees, no -> Optional.ofNullable(local.get(no)), ex::add);
        assertEquals(0, r.matched(), "纯 Unicode 空白币种（任一侧）视同缺失不判 matched");
        assertEquals(2, r.mismatched());
        assertEquals(2, ex.size(), "两侧币种缺失各落一条异常");
    }

    @Test
    void feePageAndMapOrderStripUnicodeWhitespace() throws Exception {
        LingxingTransport transport = (url, headers, body) -> "{\"code\":0,\"data\":{\"records\":["
                + "{\"outboundOrderNo\":\"" + BOM + "OBS-1" + FIGURE + "\","
                + "\"referenceNo\":\"" + FW + NBSP + "\","
                + "\"feeType\":\"" + NNBSP + "FREIGHT" + FW + "\",\"amount\":10.00,"
                + "\"currency\":\"" + FIGURE + "usd" + BOM + "\"},"
                + "{\"outboundOrderNo\":\"OBS-2\",\"amount\":1.00,"
                + "\"currency\":\"" + FW + NBSP + "\"},"
                + "{\"outboundOrderNo\":\"" + THIN + HAIR + "\",\"amount\":2.00,"
                + "\"currency\":\"USD\"}"
                + "]}}";
        List<LingxingOmsClient.RejectedOrder> ex = new ArrayList<>();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("k", "s"), () -> 1_700_000_000L, ex::add);
        var page = client.fetchFeePageResult(1, 100, null, null);
        assertEquals(1, page.fees().size(), "纯 Unicode 空白币种/单号行明示拒绝");
        assertEquals(2, page.rejections().size());
        assertEquals(1, page.rejections().get(0).index(), "拒绝索引指向原报文行");
        assertEquals(2, page.rejections().get(1).index());
        assertEquals(2, ex.size(), "拒绝行落异常队列");
        assertEquals("OBS-1", page.fees().get(0).outboundOrderNo());
        assertNull(page.fees().get(0).referenceNo(), "纯 Unicode 空白文本归一 null");
        assertEquals("FREIGHT", page.fees().get(0).feeType());
        assertEquals("USD", page.fees().get(0).currency());

        var mapper = new ObjectMapper();
        var cmd = LingxingOmsClient.mapOrder(mapper.readTree(
                "{\"outboundOrderNo\":\"" + FW + "OBS-1" + NBSP + "\","
                        + "\"customerCode\":\"" + BOM + "CUST-1" + FIGURE + "\","
                        + "\"items\":[{\"sku\":\"" + NNBSP + "SKU-1" + FW + "\",\"qty\":1}]}"));
        assertEquals("LINGXING:OBS-1", cmd.businessIdentityKey(), "身份键 Unicode 空白归一");
        assertEquals("CUST-1", cmd.storeCode());
        assertEquals("SKU-1", cmd.lines().get(0).externalSku());
    }
}
