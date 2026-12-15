package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.repo.GenericFeeRecordRepository;
import com.fleexspace.common.domain.BaseEntity;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 首页区间单量/费用卡（WP-10 盘点 #6/#7，Justin 2026-12-14 裁定）：
 * 自定义区间、默认近 7 日、出/入库双值按创建时间、服务端日期归日；
 * 响应逐仓保留仓库时区与当地时间换算。费用逐币种单列，默认已产生，
 * feeCaliber=SETTLED 保留已结算（已出账）口径。
 */
@AutoConfigureMockMvc
class HomeRangeEndpointsTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired OutboundOrderRepository outboundOrderRepository;
    @Autowired FeeDocumentRepository feeDocumentRepository;
    @Autowired GenericFeeRecordRepository genericFeeRecordRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ZoneId SERVER_ZONE = ZoneId.systemDefault();

    private JsonNode data(String path, Long tid, String... params) throws Exception {
        var req = get(path).header("X-Tenant-Id", tid);
        for (int i = 0; i < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        String body = mockMvc.perform(req).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(body).path("data");
    }

    private Customer customer(Long tid, String admin) {
        return customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "区间客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800008888", true, Set.of(),
                "cust@example.com", "13800008888"), "op");
    }

    private Warehouse warehouse(Long tid, String code, String timezone) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code + "仓");
        w.setCurrency("USD");
        w.setTimezone(timezone);
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private Instant serverNoon(LocalDate date) {
        return LocalDateTime.of(date, LocalTime.NOON).atZone(SERVER_ZONE).toInstant();
    }

    private void createdAt(BaseEntity entity, Instant instant) throws Exception {
        Field field = BaseEntity.class.getDeclaredField("createdAt");
        field.setAccessible(true);
        field.set(entity, instant);
    }

    private void inbound(Long tid, Long customerId, Long warehouseId, String docNo, LocalDate date)
            throws Exception {
        InboundOrder o = new InboundOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(customerId);
        o.setWarehouseId(warehouseId);
        o.setArrivalType(InboundOrder.ArrivalType.CARTON);
        o.setStatus(InboundOrder.Status.SUBMITTED);
        createdAt(o, serverNoon(date));
        inboundOrderRepository.save(o);
    }

    private void outbound(Long tid, Long customerId, Long warehouseId, String docNo, LocalDate date)
            throws Exception {
        OutboundOrder o = new OutboundOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(customerId);
        o.setWarehouseId(warehouseId);
        o.setChannelCode("HOME-RANGE-CH");
        createdAt(o, serverNoon(date));
        outboundOrderRepository.save(o);
    }

    private void fee(Long tid, Long customerId, Long warehouseId, String docNo, LocalDate date,
                     String currency, String amount, FeeDocument.Status status) {
        FeeDocument doc = new FeeDocument();
        doc.setTenantId(tid);
        doc.setDocNo(docNo);
        doc.setSourceType(FeeDocument.SourceType.OUTBOUND);
        doc.setSourceId(1L);
        doc.setCustomerId(customerId);
        doc.setWarehouseId(warehouseId);
        doc.setBusinessDate(date);
        doc.setCurrency(currency);
        doc.setTotalAmount(new BigDecimal(amount));
        doc.setSettlementAmount(new BigDecimal(amount));
        doc.setStatus(status);
        feeDocumentRepository.save(doc);
    }

    private void genericFee(Long tid, Long customerId, String docNo, LocalDate date,
                            String currency, String amount, GenericFeeRecord.Status status) {
        GenericFeeRecord record = new GenericFeeRecord();
        record.setTenantId(tid);
        record.setDocNo(docNo);
        record.setCustomerId(customerId);
        record.setBusinessDate(date);
        record.setCurrency(currency);
        record.setAmount(new BigDecimal(amount));
        record.setStatus(status);
        genericFeeRecordRepository.save(record);
    }

    private JsonNode feeRow(JsonNode root, String currency) {
        for (JsonNode row : root.path("feesByCurrency")) {
            if (currency.equals(row.path("currency").asText())) {
                return row;
            }
        }
        throw new AssertionError("missing fee row " + currency + " in " + root);
    }

    private JsonNode warehouseRow(JsonNode root, long warehouseId) {
        for (JsonNode row : root.path("warehouseBreakdowns")) {
            if (warehouseId == row.path("warehouseId").asLong()) {
                return row;
            }
        }
        throw new AssertionError("missing warehouse row " + warehouseId + " in " + root);
    }

    @Test
    void homeRange_threeScopes_customDefaultLocalTimeAndFeeCalibers() throws Exception {
        int n = SEQ.incrementAndGet();
        Tenant tenant = tenantService.createTenant("T-HOME-RANGE-" + n, "区间租户" + n, "5PAE");
        Long tid = tenant.getId();
        String admin = "home-range-admin-" + n;
        Customer main = customer(tid, admin);
        Customer other = customer(tid, "home-range-other-" + n);
        Warehouse la = warehouse(tid, "RANGELA-" + n, "America/Los_Angeles");
        Warehouse sh = warehouse(tid, "RANGESH-" + n, "Asia/Shanghai");

        LocalDate today = LocalDate.now(SERVER_ZONE);
        LocalDate from = today.minusDays(2);
        LocalDate to = today.minusDays(1);

        // 自定义区间内：主客户 LA 入库 2、出库 1；上海出库 1。
        inbound(tid, main.getId(), la.getId(), "HR-IB1-" + n, from);
        inbound(tid, main.getId(), la.getId(), "HR-IB2-" + n, to);
        outbound(tid, main.getId(), la.getId(), "HR-OB1-" + n, to);
        outbound(tid, main.getId(), sh.getId(), "HR-OB2-" + n, from);
        // 区间外与他客户：OMP 全租户计他客户，OMS 本客户不计。
        inbound(tid, main.getId(), la.getId(), "HR-IB-OUT-" + n, today);
        outbound(tid, other.getId(), sh.getId(), "HR-OB-OTHER-" + n, to);
        // 默认近 7 日边界：today-6 计入、today-7 不计入。
        inbound(tid, main.getId(), la.getId(), "HR-IB-D6-" + n, today.minusDays(6));
        inbound(tid, main.getId(), la.getId(), "HR-IB-D7-" + n, today.minusDays(7));

        // 费用：已产生 = BILLED+POSTED 费用单 + 未作废通用费用；已结算 = POSTED + 已出账通用费用。
        fee(tid, main.getId(), la.getId(), "HR-FEE-USD-BILLED-" + n, from,
                "USD", "10.0000", FeeDocument.Status.BILLED);
        fee(tid, main.getId(), la.getId(), "HR-FEE-USD-POSTED-" + n, to,
                "USD", "20.0000", FeeDocument.Status.POSTED);
        fee(tid, main.getId(), sh.getId(), "HR-FEE-EUR-POSTED-" + n, to,
                "EUR", "7.5000", FeeDocument.Status.POSTED);
        fee(tid, other.getId(), sh.getId(), "HR-FEE-OTHER-" + n, to,
                "USD", "100.0000", FeeDocument.Status.POSTED);
        fee(tid, main.getId(), la.getId(), "HR-FEE-OUT-" + n, today,
                "USD", "1000.0000", FeeDocument.Status.POSTED);
        genericFee(tid, main.getId(), "HR-GF-USD-UNBILLED-" + n, from,
                "USD", "3.0000", GenericFeeRecord.Status.UNBILLED);
        genericFee(tid, main.getId(), "HR-GF-EUR-BILLED-" + n, to,
                "EUR", "2.5000", GenericFeeRecord.Status.BILLED);
        genericFee(tid, main.getId(), "HR-GF-VOID-" + n, to,
                "USD", "999.0000", GenericFeeRecord.Status.VOIDED);

        JsonNode omp = data("/api/omp/home/range", tid,
                "from", from.toString(), "to", to.toString());
        assertEquals("ALL_TENANT", omp.path("scope").asText());
        assertEquals(from.toString(), omp.path("from").asText());
        assertEquals(to.toString(), omp.path("to").asText());
        assertEquals("SERVER_DATE", omp.path("dayAttribution").asText());
        assertEquals(SERVER_ZONE.getId(), omp.path("serverTimezone").asText());
        assertEquals(2, omp.path("inboundOrderCount").asLong());
        assertEquals(3, omp.path("outboundOrderCount").asLong());
        assertEquals("INCURRED", omp.path("feeCaliber").asText());
        assertEquals(133.0, feeRow(omp, "USD").path("amount").asDouble(), 0.0001);
        assertEquals(10.0, feeRow(omp, "EUR").path("amount").asDouble(), 0.0001);
        JsonNode laRow = warehouseRow(omp, la.getId());
        assertEquals("America/Los_Angeles", laRow.path("warehouseTimezone").asText());
        assertEquals(2, laRow.path("inboundOrderCount").asLong());
        assertEquals(1, laRow.path("outboundOrderCount").asLong());
        assertTrue(laRow.hasNonNull("rangeStartWarehouseLocalTime"));
        assertTrue(laRow.hasNonNull("rangeEndWarehouseLocalTime"));
        assertEquals(serverNoon(to).atZone(ZoneId.of("America/Los_Angeles")).toLocalDateTime(),
                LocalDateTime.parse(laRow.path("latestOrderCreatedAtWarehouseLocalTime").asText()));

        JsonNode ompSettled = data("/api/omp/home/range", tid,
                "from", from.toString(), "to", to.toString(), "feeCaliber", "SETTLED");
        assertEquals("SETTLED", ompSettled.path("feeCaliber").asText());
        assertEquals(120.0, feeRow(ompSettled, "USD").path("amount").asDouble(), 0.0001);
        assertEquals(10.0, feeRow(ompSettled, "EUR").path("amount").asDouble(), 0.0001);

        JsonNode wms = data("/api/wms/home/range", tid,
                "warehouseId", String.valueOf(la.getId()),
                "from", from.toString(), "to", to.toString());
        assertEquals("WAREHOUSE", wms.path("scope").asText());
        assertEquals(la.getId().longValue(), wms.path("warehouseId").asLong());
        assertEquals(2, wms.path("inboundOrderCount").asLong());
        assertEquals(1, wms.path("outboundOrderCount").asLong());
        // 通用费用无仓库归属，WMS 当前仓口径不计。
        assertEquals(30.0, feeRow(wms, "USD").path("amount").asDouble(), 0.0001);
        assertEquals(1, wms.path("feesByCurrency").size());

        JsonNode oms = data("/api/oms/home/range", tid,
                "account", admin, "from", from.toString(), "to", to.toString());
        assertEquals("CUSTOMER", oms.path("scope").asText());
        assertEquals(main.getId().longValue(), oms.path("customerId").asLong());
        assertEquals(2, oms.path("inboundOrderCount").asLong());
        assertEquals(2, oms.path("outboundOrderCount").asLong());
        assertEquals(33.0, feeRow(oms, "USD").path("amount").asDouble(), 0.0001);
        assertEquals(10.0, feeRow(oms, "EUR").path("amount").asDouble(), 0.0001);

        JsonNode defaults = data("/api/omp/home/range", tid);
        assertEquals(today.minusDays(6).toString(), defaults.path("from").asText());
        assertEquals(today.toString(), defaults.path("to").asText());
        assertEquals(4, defaults.path("inboundOrderCount").asLong());

        mockMvc.perform(get("/api/omp/home/range").header("X-Tenant-Id", tid)
                        .param("from", to.toString()).param("to", from.toString()))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/omp/home/range").header("X-Tenant-Id", tid)
                        .param("feeCaliber", "UNKNOWN"))
                .andExpect(status().isBadRequest());
    }
}
