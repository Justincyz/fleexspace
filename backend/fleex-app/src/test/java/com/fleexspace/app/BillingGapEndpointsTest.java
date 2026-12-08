package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 计费侧端点补齐包·REST 级（QA 自动化 B5 缺口登记①③④⑤⑥）：
 * ① POST /api/oms/inbound-orders 补 loadingType 录入面（TC-WP07-011 装柜方式触发腿）；
 * ③ POST /api/omp/customers/{id}/warning-balance 预警余额设置面（TC-WP07-023 设值腿）；
 * ④ POST/GET /api/omp/pricing-plans/{id}/rent-tables 仓租表保存/查询 +
 *    POST /api/omp/ops/rent-settlement/run 仓租日结手动触发（TC-WP07-018~021）；
 * ⑤ GET/POST /api/omp/customers/{id}/credit-limits 授信行读写 +
 *    POST /api/omp/ops/credit-expiry/run 授信到期清零手动触发（TC-WP07-024）；
 * ⑥ GET /api/omp/billing-settings + POST /api/omp/billing-settings/pre-charge（TC-WP07-025）。
 * 造景走服务层/仓储层（与 Wp04GapEndpointsTest 同口径），断言只走 REST；
 * 金额断言经 Jackson 解析后 BigDecimal.compareTo 比对（PG scale 回读不走 Jayway 数值类型）。
 */
@AutoConfigureMockMvc
class BillingGapEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "gap07-op";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    ZoneRepository zoneRepository;
    @Autowired
    LocationRepository locationRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    InventoryService inventoryService;

    private record Fx(long tenantId, long warehouseId, long locationId, Customer customer, String account,
                      Product sku) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-G07-" + n, "计费缺口租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("G07WH" + n);
        w.setName("计费缺口仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("G07ZP" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zone = zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("G07KW01");
        loc.setEnabled(true);
        loc = locationRepository.save(loc);
        String account = "g07cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "计费缺口客户" + n, "Gap07 Co.", "US", account, "Gap07!234567",
                account + "@example.com", "18900000027", true,
                Set.of(w.getId()), account + "@example.com", "18900000027"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customer.getId());
        p.setSku("G07-SKU-" + n);
        p.setName("计费缺口产品" + n);
        p.setLengthCm(new BigDecimal("10"));
        p.setWidthCm(new BigDecimal("10"));
        p.setHeightCm(new BigDecimal("10"));
        p.setWeightKg(new BigDecimal("0.1"));
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p = productRepository.save(p);
        return new Fx(tid, w.getId(), loc.getId(), customer, account, p);
    }

    private static JsonNode dataOf(ResultActions actions) throws Exception {
        String content = actions.andReturn().getResponse().getContentAsString();
        return MAPPER.readTree(content).path("data");
    }

    private static void assertAmount(String expected, JsonNode node) {
        assertTrue(node.isNumber(), "应为数值节点: " + node);
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()),
                "金额应为 " + expected + "，实际 " + node.decimalValue());
    }

    // ---------------------------------------------------------- ① loadingType 录入面

    @Test
    void loadingType_createWithValue_presentsOnCreateAndOmpList() throws Exception {
        Fx fx = scenario();
        String body = """
                {"customerId": %d, "warehouseId": %d, "arrivalType": "FCL_40HQ",
                 "loadingType": "PALLETIZED", "lines": [{"productId": %d, "forecastQty": 3}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), fx.sku().getId());
        mockMvc.perform(post("/api/oms/inbound-orders").param("account", fx.account())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.arrivalType").value("FCL_40HQ"))
                .andExpect(jsonPath("$.data.loadingType").value("PALLETIZED"));

        // OMP 列表回读呈现同一事实
        mockMvc.perform(get("/api/omp/inbound-orders").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].loadingType").value("PALLETIZED"));
    }

    @Test
    void loadingType_omitted_staysNull_andArrivalTypeDefaultsCarton() throws Exception {
        Fx fx = scenario();
        String body = """
                {"customerId": %d, "warehouseId": %d, "lines": [{"productId": %d, "forecastQty": 1}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), fx.sku().getId());
        mockMvc.perform(post("/api/oms/inbound-orders").param("account", fx.account())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                // arrivalType 既有默认口径不变（D-20-01：省略默认 CARTON）
                .andExpect(jsonPath("$.data.arrivalType").value("CARTON"))
                // loadingType 无默认：省略 = 未录入（null），不伪造条件事实
                .andExpect(jsonPath("$.data.loadingType").value(nullValue()));
    }

    // ---------------------------------------------------------- ③ 预警余额设置面

    @Test
    void warningBalance_setReadClear_viaRest() throws Exception {
        Fx fx = scenario();
        long cid = fx.customer().getId();

        JsonNode set = dataOf(mockMvc.perform(post("/api/omp/customers/" + cid + "/warning-balance")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warningBalance\": 200}"))
                .andExpect(status().isOk()));
        assertAmount("200", set.path("warningBalance"));
        // 读面 = 客户详情实体字段
        JsonNode read = dataOf(mockMvc.perform(get("/api/omp/customers/" + cid)
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertAmount("200", read.path("warningBalance"));

        // 传 null 清除为未配置
        JsonNode cleared = dataOf(mockMvc.perform(post("/api/omp/customers/" + cid + "/warning-balance")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warningBalance\": null}"))
                .andExpect(status().isOk()));
        assertTrue(cleared.path("warningBalance").isNull(), "清除后应为 null（未配置）");
    }

    @Test
    void warningBalance_negativeRejected_andCrossTenantNotFound() throws Exception {
        Fx fx = scenario();
        Fx other = scenario();
        long cid = fx.customer().getId();

        mockMvc.perform(post("/api/omp/customers/" + cid + "/warning-balance")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warningBalance\": -5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 跨租户：他租户名下不存在该客户 → 404
        mockMvc.perform(post("/api/omp/customers/" + cid + "/warning-balance")
                        .header("X-Tenant-Id", other.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warningBalance\": 100}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/omp/customers/99999999/warning-balance")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warningBalance\": 100}"))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------- ⑤ 授信行读写 + 到期触发

    @Test
    void creditLimits_setListOverwritePerCurrency() throws Exception {
        Fx fx = scenario();
        long cid = fx.customer().getId();

        JsonNode usd = dataOf(mockMvc.perform(post("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\": \"USD\", \"limitAmount\": 5000, \"expiryDate\": \"2027-01-31\"}"))
                .andExpect(status().isOk()));
        assertEquals("USD", usd.path("currency").asText());
        assertAmount("5000", usd.path("limitAmount"));
        assertEquals("2027-01-31", usd.path("expiryDate").asText());
        mockMvc.perform(post("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\": \"EUR\", \"limitAmount\": 3000}"))
                .andExpect(status().isOk());

        // 矩阵回读：两币种各一行（D0006）
        mockMvc.perform(get("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)));

        // 覆盖 USD 行：行数不变、额度更新，其他币种不受影响
        JsonNode overwritten = dataOf(mockMvc.perform(post("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\": \"USD\", \"limitAmount\": 8000, \"expiryDate\": \"2027-06-30\"}"))
                .andExpect(status().isOk()));
        assertAmount("8000", overwritten.path("limitAmount"));
        mockMvc.perform(get("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)));
    }

    @Test
    void creditLimits_validationAndScopeGuards() throws Exception {
        Fx fx = scenario();
        Fx other = scenario();
        long cid = fx.customer().getId();

        // 负额度 → DTO 校验 400 信封
        mockMvc.perform(post("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\": \"USD\", \"limitAmount\": -1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // 币种空白 → 400 信封
        mockMvc.perform(post("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\": \" \", \"limitAmount\": 100}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // 客户不存在 → 404（读写两面）
        mockMvc.perform(get("/api/omp/customers/99999999/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/omp/customers/99999999/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\": \"USD\", \"limitAmount\": 100}"))
                .andExpect(status().isNotFound());
        // 跨租户读 → 404，不泄露
        mockMvc.perform(get("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", other.tenantId()))
                .andExpect(status().isNotFound());
    }

    @Test
    void creditExpiryManualTrigger_clearsOnlyExpiredLines() throws Exception {
        Fx fx = scenario();
        long cid = fx.customer().getId();
        String yesterday = LocalDate.now().minusDays(1).toString();
        String tomorrow = LocalDate.now().plusDays(1).toString();

        mockMvc.perform(post("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\": \"USD\", \"limitAmount\": 5000, \"expiryDate\": \"%s\"}"
                                .formatted(yesterday)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\": \"EUR\", \"limitAmount\": 3000, \"expiryDate\": \"%s\"}"
                                .formatted(tomorrow)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/omp/ops/credit-expiry/run").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clearedCount").value(1));

        // USD 行清零且到期日清空；EUR 行不动（逐币种行执行）
        JsonNode lines = dataOf(mockMvc.perform(get("/api/omp/customers/" + cid + "/credit-limits")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(2, lines.size());
        for (JsonNode line : lines) {
            if ("USD".equals(line.path("currency").asText())) {
                assertAmount("0", line.path("limitAmount"));
                assertTrue(line.path("expiryDate").isNull(), "到期清零须清空到期日");
            } else if ("EUR".equals(line.path("currency").asText())) {
                assertAmount("3000", line.path("limitAmount"));
                assertEquals(tomorrow, line.path("expiryDate").asText());
            }
        }

        // 幂等：再触发无新增清零
        mockMvc.perform(post("/api/omp/ops/credit-expiry/run").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clearedCount").value(0));
    }

    // ---------------------------------------------------------- ④ 仓租表保存/查询 + 日结触发

    private long createApprovedPlan(Fx fx, String code) throws Exception {
        String body = """
                {"code": "%s", "name": "计费缺口方案", "type": "RECEIVABLE", "customerId": %d,
                 "warehouseId": %d, "currency": "USD", "validFrom": "2026-01-01", "validTo": "2026-12-31"}
                """.formatted(code, fx.customer().getId(), fx.warehouseId());
        String response = mockMvc.perform(post("/api/omp/pricing-plans")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long planId = Long.parseLong(response.replaceAll(".*\"id\":(\\d+).*", "$1"));
        mockMvc.perform(post("/api/omp/pricing-plans/" + planId + "/approve")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk());
        return planId;
    }

    @Test
    void rentTable_saveQueryRoundTrip_withMissingMonthWarnings() throws Exception {
        Fx fx = scenario();
        long planId = createApprovedPlan(fx, "G07-RENT-A");

        // 未配置先查 → 404 明示
        mockMvc.perform(get("/api/omp/pricing-plans/" + planId + "/rent-tables")
                        .param("inventoryType", "PRODUCT").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        // 保存：档一（1~45 天）只给 1、2 月费率 → 缺 10 个月报警；档二（46 天起）全年费率 2.5
        String body = """
                {"inventoryType": "PRODUCT", "tiers": [
                  {"fromAgeDays": 1, "toAgeDays": 45, "monthlyRates": {"1": 0, "2": 0}},
                  {"fromAgeDays": 46, "toAgeDays": null,
                   "monthlyRates": {"1": 2.5, "2": 2.5, "3": 2.5, "4": 2.5, "5": 2.5, "6": 2.5,
                                    "7": 2.5, "8": 2.5, "9": 2.5, "10": 2.5, "11": 2.5, "12": 2.5}}
                ]}
                """;
        mockMvc.perform(post("/api/omp/pricing-plans/" + planId + "/rent-tables")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.table.inventoryType").value("PRODUCT"))
                .andExpect(jsonPath("$.data.missingMonthWarnings", hasSize(10)));

        // 回读：两档、档二 12 个月费率齐、6 月费率 2.5、档一 1 月费率 0
        JsonNode view = dataOf(mockMvc.perform(get("/api/omp/pricing-plans/" + planId + "/rent-tables")
                        .param("inventoryType", "PRODUCT").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(2, view.path("tiers").size());
        assertEquals(12, view.path("tiers").get(1).path("monthlyRates").size());
        assertAmount("2.5", view.path("tiers").get(1).path("monthlyRates").path("6"));
        assertAmount("0", view.path("tiers").get(0).path("monthlyRates").path("1"));

        // 空档保存 → 服务层 400 明示
        mockMvc.perform(post("/api/omp/pricing-plans/" + planId + "/rent-tables")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryType\": \"BOX\", \"tiers\": []}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // 方案不存在 → 404
        mockMvc.perform(post("/api/omp/pricing-plans/99999999/rent-tables")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryType\": \"BOX\", \"tiers\": [{\"fromAgeDays\": 1, \"monthlyRates\": {\"1\": 1}}]}"))
                .andExpect(status().isNotFound());
        // 跨租户查 → 404
        Fx other = scenario();
        mockMvc.perform(get("/api/omp/pricing-plans/" + planId + "/rent-tables")
                        .param("inventoryType", "PRODUCT").header("X-Tenant-Id", other.tenantId()))
                .andExpect(status().isNotFound());
    }

    @Test
    void rentSettlementManualTrigger_generatesOnceAndDefaultsToYesterday() throws Exception {
        Fx fx = scenario();
        long planId = createApprovedPlan(fx, "G07-RENT-B");
        // 仓租表经 REST 保存：单档全年费率 1.0
        StringBuilder rates = new StringBuilder();
        for (int m = 1; m <= 12; m++) {
            rates.append(m > 1 ? ", " : "").append("\"").append(m).append("\": 1.0");
        }
        mockMvc.perform(post("/api/omp/pricing-plans/" + planId + "/rent-tables")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryType\": \"PRODUCT\", \"tiers\": [{\"fromAgeDays\": 1, "
                                + "\"toAgeDays\": null, \"monthlyRates\": {" + rates + "}}]}"))
                .andExpect(status().isOk());
        // 在库批次：10×10×10cm × 10 件 = 0.01 CBM，上架日 = 仓租日 - 2 天
        LocalDate rentDate = LocalDate.of(2026, 8, 20);
        inventoryService.putaway(fx.tenantId(), new InventoryService.PutawayCommand(
                fx.customer().getId(), fx.warehouseId(), fx.sku().getId(), fx.locationId(),
                rentDate.minusDays(2), null, Inventory.Quality.POSITIVE, 10, "TEST", "G07-RENT-B1"), OP);

        mockMvc.perform(post("/api/omp/ops/rent-settlement/run")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rentDate\": \"2026-08-20\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rentDate").value("2026-08-20"))
                .andExpect(jsonPath("$.data.createdCount").value(1));
        // 幂等：同日再触发不重复出单
        mockMvc.perform(post("/api/omp/ops/rent-settlement/run")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rentDate\": \"2026-08-20\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createdCount").value(0));
        // 无请求体触发：默认前一日（与定时任务 T+1 同口径），回显实际结算日
        mockMvc.perform(post("/api/omp/ops/rent-settlement/run").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rentDate").value(LocalDate.now().minusDays(1).toString()));
    }

    // ---------------------------------------------------------- ⑥ 全局计费设置

    @Test
    void billingSettings_defaultThenUpdatePreCharge() throws Exception {
        Fx fx = scenario();
        Fx other = scenario();

        // 未保存过 → 默认口径（关、名单空）
        mockMvc.perform(get("/api/omp/billing-settings").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.preChargeEnabled").value(false))
                .andExpect(jsonPath("$.data.preChargeCustomerIds", hasSize(0)));

        mockMvc.perform(post("/api/omp/billing-settings/pre-charge")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"preChargeEnabled\": true, \"preChargeCustomerIds\": [%d]}"
                                .formatted(fx.customer().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.preChargeEnabled").value(true))
                .andExpect(jsonPath("$.data.preChargeCustomerIds",
                        contains(fx.customer().getId().intValue())));
        mockMvc.perform(get("/api/omp/billing-settings").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.preChargeEnabled").value(true));

        // 租户隔离：他租户仍为默认
        mockMvc.perform(get("/api/omp/billing-settings").header("X-Tenant-Id", other.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.preChargeEnabled").value(false));

        // 关闭 + 清空名单（空名单 = 全客户，仅在开关开启时有意义）
        mockMvc.perform(post("/api/omp/billing-settings/pre-charge")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"preChargeEnabled\": false, \"preChargeCustomerIds\": []}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.preChargeEnabled").value(false))
                .andExpect(jsonPath("$.data.preChargeCustomerIds", hasSize(0)));
    }
}
