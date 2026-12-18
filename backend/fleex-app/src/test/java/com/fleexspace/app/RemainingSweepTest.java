package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 剩余登记项清扫（backend §115）：① platformFulfillmentRef 持久化
 * （§92/§105 登记）；② 存量连接 capabilityJson 刷新（§85/§86 登记）；
 * ③ 入库试算面（§88 登记）。造景走服务层，断言走 REST/仓储回读。
 */
@AutoConfigureMockMvc
class RemainingSweepTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "sweep-op";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired CustomerService customerService;
    @Autowired PricingPlanService planService;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired IntegrationConnectionRepository connectionRepository;
    @Autowired OrderPoolService poolService;
    @Autowired OrderPoolEntryRepository poolRepository;

    private record Fx(long tenantId, long warehouseId, String warehouseCode, Customer customer) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-SWEEP-" + n, "清扫租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("SWEEPWH" + n);
        w.setName("清扫仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        String account = "sweepcust" + n;
        Customer customer = customerService.createCustomer(tid,
                new CustomerService.CreateCustomerCommand(
                        "清扫客户" + n, "Sweep Co.", "US", account, "Sweep!234567",
                        account + "@example.com", "18900000029", true,
                        Set.of(w.getId()), account + "@example.com", "18900000029"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, w.getId(), w.getCode(), customer);
    }

    private static JsonNode dataOf(ResultActions actions) throws Exception {
        String content = actions.andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(content).path("data");
    }

    @Test
    void platformFulfillmentRef_persistedAndPresented() throws Exception {
        Fx fx = scenario();
        IntegrationConnection backing = connectionService.createPlatformBacking(
                fx.tenantId(), fx.customer().getId(), "SHOPIFY", "sweep-shop",
                List.of(fx.warehouseId()), false, OP);
        var cmd = new OrderPoolService.PushOrderCommand(
                "EXT-SWEEP-1", "SHOPIFY:sweep-shop:EXT-SWEEP-1", "1001", "sweep-shop",
                fx.warehouseCode(), "USPS", "收件人", "US", "CA", "LA", "1 Main St",
                "90210", new BigDecimal("10"), "USD",
                List.of(new OrderPoolService.PushLine("SKU-SWEEP", 1, null,
                        null, null, null, null, null)),
                "gid://shopify/FulfillmentOrder/42");
        var receipt = poolService.push(backing, cmd, "payload");
        assertTrue(receipt.poolDocNo() != null, "推单应进池: " + receipt);
        var entry = poolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                fx.tenantId(), backing.getId(), "EXT-SWEEP-1").orElseThrow();
        assertEquals("gid://shopify/FulfillmentOrder/42", entry.getPlatformFulfillmentRef());

        JsonNode pool = dataOf(mockMvc.perform(get("/api/omp/integration/order-pool")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        boolean found = false;
        for (JsonNode row : pool) {
            if (receipt.poolDocNo().equals(row.path("docNo").asText())) {
                assertEquals("gid://shopify/FulfillmentOrder/42",
                        row.path("platformFulfillmentRef").asText());
                found = true;
            }
        }
        assertTrue(found, "订单池列表应含该单");
    }

    @Test
    void staleCapabilityJson_refreshedOnList() throws Exception {
        Fx fx = scenario();
        IntegrationConnection conn = connectionService.create(fx.tenantId(),
                new IntegrationConnectionService.CreateConnectionCommand(
                        fx.customer().getId(), "ERP-SWEEP", null,
                        List.of(fx.warehouseId()), false, null, null), OP);
        // 模拟存量旧声明（A1/A2 前形态：仅出库单、费用 NONE_PHASE1）
        conn.setCapabilityJson("{\"documentTypes\":[\"OUTBOUND_ORDER\"],"
                + "\"feeDataForm\":\"NONE_PHASE1\",\"rateLimitPerMinute\":600}");
        connectionRepository.save(conn);

        JsonNode list = dataOf(mockMvc.perform(get("/api/omp/integration/connections")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        String capability = null;
        for (JsonNode row : list) {
            if (row.path("id").asLong() == conn.getId()) {
                capability = row.path("capabilityJson").asText();
            }
        }
        assertTrue(capability != null && capability.contains("INBOUND_FORECAST")
                        && capability.contains("RETURN_FORECAST")
                        && capability.contains("FEE_DETAIL_CALLBACK"),
                "存量能力声明应刷新为现行矩阵: " + capability);
        // 落库同步刷新（非仅呈现派生）
        String persisted = connectionRepository
                .findByTenantIdAndId(fx.tenantId(), conn.getId()).orElseThrow()
                .getCapabilityJson();
        assertEquals(capability, persisted);
    }

    @Test
    void inboundTrial_countsInboundOperationFeesOnly() throws Exception {
        Fx fx = scenario();
        PricingPlan plan = new PricingPlan();
        plan.setCode("QS-SWEEP-IN");
        plan.setName("清扫入库方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(fx.customer().getId());
        plan.setWarehouseId(fx.warehouseId());
        plan.setCurrency("USD");
        plan.setValidFrom(LocalDate.of(2026, 1, 1));
        plan.setValidTo(LocalDate.of(2026, 12, 31));
        plan = planService.approvePlan(fx.tenantId(),
                planService.createPlan(fx.tenantId(), plan, OP).getId(), OP);
        // 入库合格箱费 2/箱（≤50lb）+ 出库费 9/件（不应计入入库试算）
        for (String[] item : new String[][]{
                {"清扫入库箱费", "INBOUND_OPERATION", "ELIGIBLE_BOX_QTY", "2"},
                {"清扫出库件费", "OUTBOUND_OPERATION", "QTY", "9"}}) {
            String extra = "ELIGIBLE_BOX_QTY".equals(item[2])
                    ? ",\"boxWeightLimitLb\":50,\"applicableChannels\":[\"ALL_CHANNELS\"]"
                    : ",\"applicableChannels\":[\"ALL_CHANNELS\"]";
            JsonNode feeItem = dataOf(mockMvc.perform(post("/api/omp/fee-items")
                            .header("X-Tenant-Id", fx.tenantId())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"%s\",\"category\":\"%s\",\"calcVariable\":\"%s\","
                                    .formatted(item[0], item[1], item[2])
                                    + "\"pricingMode\":\"PER_UNIT\"" + extra
                                    + ",\"rules\":[{\"conditions\":[],\"tiers\":[{\"rangeFrom\":null,"
                                    + "\"rangeTo\":null,\"unitPrice\":" + item[3] + "}]}]}"))
                    .andExpect(status().isOk()));
            mockMvc.perform(post("/api/omp/pricing-plans/{id}/fee-items", plan.getId())
                            .header("X-Tenant-Id", fx.tenantId())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"feeItemId\": %d, \"confirmed\": true}"
                                    .formatted(feeItem.path("id").asLong())))
                    .andExpect(status().isOk());
        }

        JsonNode trial = dataOf(mockMvc.perform(post("/api/omp/freight/trial-inbound")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\": %d, \"warehouseId\": %d,"
                                .formatted(fx.customer().getId(), fx.warehouseId())
                                + " \"businessDate\": \"2026-06-15\", \"actualWeightKg\": 63.5,"
                                + " \"qty\": 3, \"boxWeightsLb\": [10, 50, 80]}"))
                .andExpect(status().isOk()));
        // 合格箱 2 × 2 = 4；出库费不计；物流费恒 0（入库无尾程）
        assertEquals(0, new BigDecimal("4").compareTo(
                trial.path("operationFeeTotal").decimalValue()));
        assertEquals(0, BigDecimal.ZERO.compareTo(
                trial.path("freightTotal").decimalValue()));
        assertEquals(0, new BigDecimal("4").compareTo(
                trial.path("total").decimalValue()));
    }
}
