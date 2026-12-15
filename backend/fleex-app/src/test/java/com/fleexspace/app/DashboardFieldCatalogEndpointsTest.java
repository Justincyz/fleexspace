package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.repo.GenericFeeRecordRepository;
import com.fleexspace.common.domain.BaseEntity;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.ExceptionParcelRepository;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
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
import org.springframework.http.MediaType;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 看板字段目录（D0017 B5 / P0017 规格 §9.2）：后端字段目录全量备齐
 * （key/名称/分类/单位/公式口径/数据来源/适用端/可配参数/默认显隐与排序），
 * 前端按 key 一一映射；客户在 UI 勾选的字段/顺序/显隐/参数按账号保存；
 * 取值面三端同源同一目录，范围口径同首页（OMP 全租户 / WMS 当前仓 /
 * OMS 本客户子账号收窄）。周转率/周转天数/存销比公式字段进目录、口径
 * 明示可配；人效字段入目录但采集面未定，取值明示 NOT_COLLECTED 不臆造。
 */
@AutoConfigureMockMvc
class DashboardFieldCatalogEndpointsTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired OutboundOrderRepository outboundOrderRepository;
    @Autowired FeeDocumentRepository feeDocumentRepository;
    @Autowired GenericFeeRecordRepository genericFeeRecordRepository;
    @Autowired InventoryRepository inventoryRepository;
    @Autowired InventoryTransactionRepository inventoryTransactionRepository;
    @Autowired ExceptionParcelRepository exceptionParcelRepository;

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

    private JsonNode fieldRow(JsonNode fields, String key) {
        for (JsonNode row : fields) {
            if (key.equals(row.path("key").asText())) {
                return row;
            }
        }
        throw new AssertionError("missing field " + key + " in " + fields);
    }

    private JsonNode valueRow(JsonNode values, String key) {
        for (JsonNode row : values.path("values")) {
            if (key.equals(row.path("key").asText())) {
                return row;
            }
        }
        throw new AssertionError("missing value " + key + " in " + values);
    }

    private Customer customer(Long tid, String admin) {
        return customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "看板客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800008888", true, Set.of(),
                "cust@example.com", "13800008888"), "op");
    }

    private Warehouse warehouse(Long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code + "仓");
        w.setCurrency("USD");
        w.setTimezone("UTC");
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

    private void stock(Long tid, Long customerId, Long warehouseId, long productId,
                       Inventory.Quality quality, int total, int available, int locked,
                       LocalDate batchNo) {
        Inventory row = new Inventory();
        row.setTenantId(tid);
        row.setCustomerId(customerId);
        row.setWarehouseId(warehouseId);
        row.setProductId(productId);
        row.setLocationId(9000L + productId);
        row.setBatchNo(batchNo);
        row.setQuality(quality);
        row.setQtyTotal(total);
        row.setQtyAvailable(available);
        row.setQtyLocked(locked);
        inventoryRepository.save(row);
    }

    private void deductTx(Long tid, Long customerId, Long warehouseId, long productId,
                          int qty, LocalDate date) {
        InventoryTransaction tx = new InventoryTransaction();
        tx.setTenantId(tid);
        tx.setInventoryId(1L);
        tx.setCustomerId(customerId);
        tx.setWarehouseId(warehouseId);
        tx.setProductId(productId);
        tx.setType(InventoryTransaction.TxType.DEDUCT_OUT);
        tx.setDocType("OUTBOUND_ORDER");
        tx.setDocNo("DASH-OB-TX");
        tx.setDeltaTotal(-qty);
        tx.setDeltaAvailable(0);
        tx.setDeltaLocked(-qty);
        tx.setOccurredAt(serverNoon(date));
        inventoryTransactionRepository.save(tx);
    }

    @Test
    void dashboard_catalogConfigAndValues_threeScopes() throws Exception {
        int n = SEQ.incrementAndGet();
        Tenant tenant = tenantService.createTenant("T-DASH-" + n, "看板租户" + n, "5PAE");
        Long tid = tenant.getId();
        String admin = "dash-admin-" + n;
        Customer main = customer(tid, admin);
        Customer other = customer(tid, "dash-other-" + n);
        Warehouse la = warehouse(tid, "DASHLA-" + n);
        Warehouse sh = warehouse(tid, "DASHSH-" + n);
        LocalDate today = LocalDate.now(SERVER_ZONE);
        LocalDate from = today.minusDays(6);

        // 库存：主客户 LA 正品 100（可用80/锁定20）+ 次品 5；他客户上海 50。
        stock(tid, main.getId(), la.getId(), 101L, Inventory.Quality.POSITIVE, 100, 80, 20, today.minusDays(100));
        stock(tid, main.getId(), la.getId(), 102L, Inventory.Quality.DEFECTIVE, 5, 5, 0, today.minusDays(10));
        stock(tid, other.getId(), sh.getId(), 103L, Inventory.Quality.POSITIVE, 50, 50, 0, today.minusDays(10));
        // 区间内出库扣减 30 件（周转分子），区间外 999 不计。
        deductTx(tid, main.getId(), la.getId(), 101L, 30, today.minusDays(1));
        deductTx(tid, main.getId(), la.getId(), 101L, 999, today.minusDays(30));

        InboundOrder ib = new InboundOrder();
        ib.setTenantId(tid); ib.setDocNo("DASH-IB-" + n);
        ib.setCustomerId(main.getId()); ib.setWarehouseId(la.getId());
        ib.setArrivalType(InboundOrder.ArrivalType.CARTON);
        ib.setStatus(InboundOrder.Status.SUBMITTED);
        createdAt(ib, serverNoon(today.minusDays(1)));
        inboundOrderRepository.save(ib);

        OutboundOrder ob = new OutboundOrder();
        ob.setTenantId(tid); ob.setDocNo("DASH-OB-" + n);
        ob.setCustomerId(main.getId()); ob.setWarehouseId(la.getId());
        ob.setChannelCode("DASH-CH");
        ob.setWmsStatus(OutboundOrder.WmsStatus.PENDING);
        createdAt(ob, serverNoon(today.minusDays(1)));
        outboundOrderRepository.save(ob);

        FeeDocument fee = new FeeDocument();
        fee.setTenantId(tid); fee.setDocNo("DASH-FEE-" + n);
        fee.setSourceType(FeeDocument.SourceType.OUTBOUND); fee.setSourceId(1L);
        fee.setCustomerId(main.getId()); fee.setWarehouseId(la.getId());
        fee.setBusinessDate(today.minusDays(1)); fee.setCurrency("USD");
        fee.setTotalAmount(new BigDecimal("42.5000"));
        fee.setSettlementAmount(new BigDecimal("42.5000"));
        fee.setStatus(FeeDocument.Status.POSTED);
        feeDocumentRepository.save(fee);

        GenericFeeRecord gf = new GenericFeeRecord();
        gf.setTenantId(tid); gf.setDocNo("DASH-GF-" + n);
        gf.setCustomerId(main.getId()); gf.setBusinessDate(today.minusDays(1));
        gf.setCurrency("EUR"); gf.setAmount(new BigDecimal("3.0000"));
        gf.setStatus(GenericFeeRecord.Status.UNBILLED);
        genericFeeRecordRepository.save(gf);

        ExceptionParcel parcel = new ExceptionParcel();
        parcel.setTenantId(tid); parcel.setDocNo("DASH-EXC-" + n);
        parcel.setWarehouseId(la.getId()); parcel.setCustomerId(main.getId());
        parcel.setTrackingNo("DASH-TRK-" + n); parcel.setQty(2);
        parcel.setType(ExceptionParcel.Type.DAMAGED);
        parcel.setLocationId(9101L);
        parcel.setStatus(ExceptionParcel.Status.PENDING);
        exceptionParcelRepository.save(parcel);

        // ① 字段目录：三端同源、按适用端过滤，公式字段口径明示可配。
        JsonNode ompFields = data("/api/omp/dashboard/fields", tid).path("fields");
        assertTrue(ompFields.size() >= 40, "catalog fields=" + ompFields.size());
        JsonNode turnover = fieldRow(ompFields, "inventory_turnover_rate");
        assertEquals("TURNOVER", turnover.path("category").asText());
        assertTrue(turnover.path("formula").asText().contains("出库扣减"));
        assertTrue(turnover.path("configurableParams").toString().contains("windowDays"));
        fieldRow(ompFields, "turnover_days");
        fieldRow(ompFields, "stock_to_sales_ratio");
        fieldRow(ompFields, "customer_total");
        JsonNode efficiency = fieldRow(ompFields, "outbound_orders_per_operator");
        assertEquals("NOT_COLLECTED", efficiency.path("valueStatus").asText());
        JsonNode omsFields = data("/api/oms/dashboard/fields", tid, "account", admin).path("fields");
        fieldRow(omsFields, "inventory_turnover_rate");
        assertTrue(omsFields.toString().indexOf("customer_total") < 0, "OMS 不应含 OMP 主数据字段");
        JsonNode wmsFields = data("/api/wms/dashboard/fields", tid,
                "warehouseId", String.valueOf(la.getId())).path("fields");
        fieldRow(wmsFields, "pending_outbound_count");

        // ② 配置：无保存时回默认勾选；PUT 自定义顺序/显隐/参数后按账号持久。
        JsonNode defaultConfig = data("/api/oms/dashboard/config", tid, "account", admin);
        assertEquals(false, defaultConfig.path("customized").asBoolean());
        assertTrue(defaultConfig.path("items").size() > 0);
        String putBody = """
                {"items":[
                  {"key":"inventory_turnover_rate","visible":true,"sortOrder":1,"params":{"windowDays":7}},
                  {"key":"stock_total_qty","visible":true,"sortOrder":2,"params":{}},
                  {"key":"fee_incurred_by_currency","visible":false,"sortOrder":3,"params":{}}
                ]}""";
        String putResp = mockMvc.perform(put("/api/oms/dashboard/config")
                        .header("X-Tenant-Id", tid).param("account", admin)
                        .contentType(MediaType.APPLICATION_JSON).content(putBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode saved = MAPPER.readTree(putResp).path("data");
        assertEquals(true, saved.path("customized").asBoolean());
        assertEquals(3, saved.path("items").size());
        JsonNode reread = data("/api/oms/dashboard/config", tid, "account", admin);
        assertEquals("inventory_turnover_rate", reread.path("items").get(0).path("key").asText());
        assertEquals(7, reread.path("items").get(0).path("params").path("windowDays").asInt());
        // 他账号不受影响（仍默认）。
        JsonNode otherConfig = data("/api/oms/dashboard/config", tid,
                "account", "dash-other-" + n);
        assertEquals(false, otherConfig.path("customized").asBoolean());
        // 非法字段 key / 重复 key / 不适用本端字段均 400 明示。
        mockMvc.perform(put("/api/oms/dashboard/config").header("X-Tenant-Id", tid)
                        .param("account", admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"key\":\"no_such_field\",\"visible\":true,\"sortOrder\":1}]}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/oms/dashboard/config").header("X-Tenant-Id", tid)
                        .param("account", admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"key\":\"stock_total_qty\",\"visible\":true,\"sortOrder\":1},"
                                + "{\"key\":\"stock_total_qty\",\"visible\":true,\"sortOrder\":2}]}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/oms/dashboard/config").header("X-Tenant-Id", tid)
                        .param("account", admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"key\":\"customer_total\",\"visible\":true,\"sortOrder\":1}]}"))
                .andExpect(status().isBadRequest());

        // ③ 取值：OMS 按保存配置只回可见字段、顺序同配置；公式口径逐值。
        JsonNode omsValues = data("/api/oms/dashboard/values", tid, "account", admin,
                "from", from.toString(), "to", today.toString());
        assertEquals("CUSTOMER", omsValues.path("scope").asText());
        assertEquals(2, omsValues.path("values").size());
        assertEquals("inventory_turnover_rate", omsValues.path("values").get(0).path("key").asText());
        // 周转率 = 区间出库扣减 30 / 期末在库正品 100 = 0.3
        assertEquals(0.3, valueRow(omsValues, "inventory_turnover_rate").path("value").asDouble(), 0.000001);
        assertEquals(105.0, valueRow(omsValues, "stock_total_qty").path("value").asDouble(), 0.000001);

        // ④ 取值 keys 显式指定：三端范围口径同首页。
        JsonNode ompValues = data("/api/omp/dashboard/values", tid,
                "from", from.toString(), "to", today.toString(),
                "keys", "stock_total_qty,inbound_order_count,outbound_order_count,"
                        + "fee_incurred_by_currency,exception_parcel_pending_count,"
                        + "turnover_days,stock_to_sales_ratio,outbound_orders_per_operator");
        assertEquals("ALL_TENANT", ompValues.path("scope").asText());
        assertEquals(155.0, valueRow(ompValues, "stock_total_qty").path("value").asDouble(), 0.000001);
        assertEquals(1.0, valueRow(ompValues, "inbound_order_count").path("value").asDouble(), 0.000001);
        assertEquals(1.0, valueRow(ompValues, "outbound_order_count").path("value").asDouble(), 0.000001);
        assertEquals(1.0, valueRow(ompValues, "exception_parcel_pending_count").path("value").asDouble(), 0.000001);
        JsonNode feeValue = valueRow(ompValues, "fee_incurred_by_currency");
        assertEquals(2, feeValue.path("valuesByCurrency").size());
        assertEquals("EUR", feeValue.path("valuesByCurrency").get(0).path("currency").asText());
        assertEquals(3.0, feeValue.path("valuesByCurrency").get(0).path("amount").asDouble(), 0.0001);
        assertEquals("USD", feeValue.path("valuesByCurrency").get(1).path("currency").asText());
        assertEquals(42.5, feeValue.path("valuesByCurrency").get(1).path("amount").asDouble(), 0.0001);
        // 周转天数 = 区间天数7 / 周转率(30/150正品在库=0.2) = 35；存销比 = 150 / (30/7) = 35
        assertEquals(35.0, valueRow(ompValues, "turnover_days").path("value").asDouble(), 0.000001);
        assertEquals(35.0, valueRow(ompValues, "stock_to_sales_ratio").path("value").asDouble(), 0.000001);
        JsonNode effValue = valueRow(ompValues, "outbound_orders_per_operator");
        assertTrue(effValue.path("value").isNull());
        assertEquals("NOT_COLLECTED", effValue.path("valueStatus").asText());

        JsonNode wmsValues = data("/api/wms/dashboard/values", tid,
                "warehouseId", String.valueOf(la.getId()),
                "from", from.toString(), "to", today.toString(),
                "keys", "stock_total_qty,pending_outbound_count,fee_incurred_by_currency");
        assertEquals("WAREHOUSE", wmsValues.path("scope").asText());
        assertEquals(105.0, valueRow(wmsValues, "stock_total_qty").path("value").asDouble(), 0.000001);
        assertEquals(1.0, valueRow(wmsValues, "pending_outbound_count").path("value").asDouble(), 0.000001);
        // 通用费用无仓库归属，WMS 不计：只有 USD 费用单。
        assertEquals(1, valueRow(wmsValues, "fee_incurred_by_currency")
                .path("valuesByCurrency").size());
    }
}
