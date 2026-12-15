package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightTemplate;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.service.BandImportService;
import com.fleexspace.billing.freight.service.FreightTemplateService;
import com.fleexspace.billing.freight.service.ZoneSchemeService;
import com.fleexspace.billing.service.PricingPlanService;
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
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 物流费端点补齐包·REST 级（QA 自动化 B6 缺口登记①②③ + 注记小项）：
 * ① POST/GET /api/omp/pricing-plans/{id}/freights + DELETE .../freights/{freightId}（TC-WP08 关联腿）；
 * ② POST/GET /api/omp/freight/{templates|freights}/{id}/zone-params（TC-WP08-029~033 配置面）；
 * ③ POST /api/oms/billing/trial（TC-WP08-027 OMS 腿，与 OMP 试算同源同值 + 账号客户范围守卫）；
 * 小项 GET /api/omp/freight/freights 列表、GET /api/omp/freight/freights/{id}/surcharges 回读。
 * 造景走服务层/仓储层（与 BillingGapEndpointsTest 同口径），断言只走 REST；
 * 金额断言经 Jackson 解析后 BigDecimal.compareTo 比对（PG scale 回读口径）。
 */
@AutoConfigureMockMvc
class FreightGapEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "gap08-op";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    PricingPlanService planService;
    @Autowired
    ZoneSchemeService zoneSchemeService;
    @Autowired
    FreightTemplateService templateService;
    @Autowired
    BandImportService bandImportService;

    private record Fx(long tenantId, long warehouseId, Customer customer, String account) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-G08-" + n, "物流费缺口租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("G08WH" + n);
        w.setName("物流费缺口仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        String account = "g08cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "物流费缺口客户" + n, "Gap08 Co.", "US", account, "Gap08!234567",
                account + "@example.com", "18900000028", true,
                Set.of(w.getId()), account + "@example.com", "18900000028"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, w.getId(), customer, account);
    }

    private PricingPlan approvedPlan(Fx fx, String code) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(code);
        plan.setName("物流费缺口方案-" + code);
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(fx.customer().getId());
        plan.setWarehouseId(fx.warehouseId());
        plan.setCurrency("USD");
        plan.setValidFrom(LocalDate.of(2026, 1, 1));
        plan.setValidTo(LocalDate.of(2026, 12, 31));
        plan = planService.createPlan(fx.tenantId(), plan, OP);
        return planService.approvePlan(fx.tenantId(), plan.getId(), OP);
    }

    /** 直建物流费（REST），返回 id。 */
    private long createFreight(Fx fx, String name, String channelCode) throws Exception {
        String body = """
                {"name": "%s", "channelCode": "%s", "method": "BAND_TOTAL", "unitSystem": "KG",
                 "divisor": 5000, "weightCarry": false}
                """.formatted(name, channelCode);
        ResultActions actions = mockMvc.perform(post("/api/omp/freight/freights")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        return dataOf(actions).path("id").asLong();
    }

    private static JsonNode dataOf(ResultActions actions) throws Exception {
        // 显式 UTF-8 解码：getContentAsString() 默认字符集会把中文断言读成乱码
        String content = actions.andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return MAPPER.readTree(content).path("data");
    }

    private static void assertAmount(String expected, JsonNode node) {
        assertTrue(node.isNumber(), "应为数值节点: " + node);
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()),
                "金额应为 " + expected + "，实际 " + node.decimalValue());
    }

    // ---------------------------------------------------------- ① 方案↔物流费关联

    @Test
    void attachDetach_lifecycleAndGuards() throws Exception {
        Fx fx = scenario();
        PricingPlan plan = approvedPlan(fx, "QS-G08-01");
        long freightA = createFreight(fx, "关联费A", "G08CHA");
        long freightB = createFreight(fx, "关联费B同渠道", "G08CHA");
        long freightC = createFreight(fx, "关联费C异渠道", "G08CHC");

        // 挂载 → 回执挂载行
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"freightId\": %d}".formatted(freightA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.planId").value(plan.getId()))
                .andExpect(jsonPath("$.data.freightId").value(freightA));

        // 回读清单 1 条
        JsonNode list = dataOf(mockMvc.perform(get("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(1, list.size());
        assertEquals(freightA, list.get(0).path("freightId").asLong());

        // 同一物流费重复挂载 → 400 明示（唯一约束显式化，不撞库 500）
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"freightId\": %d}".formatted(freightA)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("请勿重复挂载")));

        // 同渠道他费 → 400 一渠道一条（既有口径）
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"freightId\": %d}".formatted(freightB)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("一渠道一条")));

        // 异渠道挂载成功 → 清单 2 条
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"freightId\": %d}".formatted(freightC)))
                .andExpect(status().isOk());
        list = dataOf(mockMvc.perform(get("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(2, list.size());

        // 解绑 → 回执为被解绑行；清单剩 1 条
        mockMvc.perform(delete("/api/omp/pricing-plans/{id}/freights/{freightId}", plan.getId(), freightA)
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.freightId").value(freightA));
        list = dataOf(mockMvc.perform(get("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(1, list.size());
        assertEquals(freightC, list.get(0).path("freightId").asLong());

        // 再解绑同一条 → 400 未挂载明示（不静默成功）
        mockMvc.perform(delete("/api/omp/pricing-plans/{id}/freights/{freightId}", plan.getId(), freightA)
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("未挂载该物流费")));

        // 方案不存在 / 物流费不存在 / freightId 省略（DTO 校验）/ 跨租户
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/freights", 999999999L)
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"freightId\": %d}".formatted(freightC)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("报价方案不存在")));
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"freightId\": 999999999}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("物流费不存在")));
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        Fx other = scenario();
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", other.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"freightId\": %d}".formatted(freightC)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("报价方案不存在")));
    }

    // ---------------------------------------------------------- ② 分区参数

    @Test
    void zoneParams_templateAndFreight_upsertAndReadback() throws Exception {
        Fx fx = scenario();
        var scheme = zoneSchemeService.saveScheme(fx.tenantId(), null, "参数分区", "US",
                List.of(new ZoneSchemeService.RowInput("Z1", "90000", "99999")), OP).scheme();
        FreightTemplate template = templateService.save(fx.tenantId(), null,
                new FreightTemplateService.TemplateInput("公式模板", FreightMethod.FORMULA, WeightUnit.KG,
                        5000, false, scheme.getId(), null, null, null, null, null, null, null, null), OP);

        // 模板参数保存（公式型 B/P/M）→ 回执字段
        mockMvc.perform(post("/api/omp/freight/templates/{id}/zone-params", template.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zoneCode\": \"Z1\", \"baseFee\": 2, \"unitPrice\": 3, \"minCharge\": 5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.zoneCode").value("Z1"));
        JsonNode params = dataOf(mockMvc.perform(get("/api/omp/freight/templates/{id}/zone-params", template.getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(1, params.size());
        assertAmount("2", params.get(0).path("baseFee"));
        assertAmount("3", params.get(0).path("unitPrice"));
        assertAmount("5", params.get(0).path("minCharge"));

        // 同分区重复保存 → upsert 更新既有行（仍 1 行、值更新），不产生重复行
        mockMvc.perform(post("/api/omp/freight/templates/{id}/zone-params", template.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zoneCode\": \"Z1\", \"baseFee\": 2, \"unitPrice\": 3.5, \"minCharge\": 5}"))
                .andExpect(status().isOk());
        params = dataOf(mockMvc.perform(get("/api/omp/freight/templates/{id}/zone-params", template.getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(1, params.size());
        assertAmount("3.5", params.get(0).path("unitPrice"));

        // 从模板生成物流费 → 参数随快照深拷贝（物流费侧回读 1 行、值一致）
        JsonNode freight = dataOf(mockMvc.perform(post("/api/omp/freight/freights/from-template")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateId\": %d, \"name\": \"公式物流费\", \"channelCode\": \"G08FRM\"}"
                                .formatted(template.getId())))
                .andExpect(status().isOk()));
        long freightId = freight.path("id").asLong();
        params = dataOf(mockMvc.perform(get("/api/omp/freight/freights/{id}/zone-params", freightId)
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(1, params.size());
        assertAmount("3.5", params.get(0).path("unitPrice"));

        // 物流费侧补首续重字段（同分区 upsert 合并到同一行）
        mockMvc.perform(post("/api/omp/freight/freights/{id}/zone-params", freightId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zoneCode\": \"Z1\", \"baseFee\": 2, \"unitPrice\": 3.5, \"minCharge\": 5,"
                                + " \"firstWeight\": 1, \"firstPrice\": 4, \"continuedUnitPrice\": 1.5}"))
                .andExpect(status().isOk());
        params = dataOf(mockMvc.perform(get("/api/omp/freight/freights/{id}/zone-params", freightId)
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(1, params.size());
        assertAmount("1", params.get(0).path("firstWeight"));
        assertAmount("4", params.get(0).path("firstPrice"));
        assertAmount("1.5", params.get(0).path("continuedUnitPrice"));

        // 归属不存在 / zoneCode 省略（DTO 校验）
        mockMvc.perform(post("/api/omp/freight/templates/{id}/zone-params", 999999999L)
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zoneCode\": \"Z1\", \"baseFee\": 1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("运费模板不存在")));
        mockMvc.perform(get("/api/omp/freight/freights/{id}/zone-params", 999999999L)
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("物流费不存在")));
        mockMvc.perform(post("/api/omp/freight/freights/{id}/zone-params", freightId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseFee\": 1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // ---------------------------------------------------------- 小项：物流费列表 + 附加费回读

    @Test
    void freightList_andSurchargeReadback() throws Exception {
        Fx fx = scenario();
        long a = createFreight(fx, "列表费A", "G08LSTA");
        long b = createFreight(fx, "列表费B", "G08LSTB");

        JsonNode list = dataOf(mockMvc.perform(get("/api/omp/freight/freights")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(2, list.size());
        assertEquals(a, list.get(0).path("id").asLong());
        assertEquals(b, list.get(1).path("id").asLong());
        // 租户隔离：他租户列表为空
        Fx other = scenario();
        JsonNode otherList = dataOf(mockMvc.perform(get("/api/omp/freight/freights")
                        .header("X-Tenant-Id", other.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(0, otherList.size());

        // 保存附加费（带窗口 + 省州费率）→ 回读装配一致
        mockMvc.perform(post("/api/omp/freight/surcharges")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"freightId": %d, "name": "偏远附加费", "category": "GENERAL", "calcType": "FIXED",
                                 "amount": 3.25, "sortOrder": 1,
                                 "windows": [{"fromDate": "2026-01-01", "toDate": "2026-12-31"}],
                                 "provinceRates": [{"province": "AK", "ratePct": 10}]}
                                """.formatted(a)))
                .andExpect(status().isOk());
        JsonNode views = dataOf(mockMvc.perform(get("/api/omp/freight/freights/{id}/surcharges", a)
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(1, views.size());
        assertEquals("偏远附加费", views.get(0).path("surcharge").path("name").asText());
        assertAmount("3.25", views.get(0).path("surcharge").path("amount"));
        assertEquals(1, views.get(0).path("windows").size());
        assertEquals("2026-01-01", views.get(0).path("windows").get(0).path("fromDate").asText());
        assertEquals(1, views.get(0).path("provinceRates").size());
        assertEquals("AK", views.get(0).path("provinceRates").get(0).path("province").asText());
        // 无附加费的物流费回空列；不存在回 400 明示
        JsonNode empty = dataOf(mockMvc.perform(get("/api/omp/freight/freights/{id}/surcharges", b)
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(0, empty.size());
        mockMvc.perform(get("/api/omp/freight/freights/{id}/surcharges", 999999999L)
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("物流费不存在")));
    }

    // ---------------------------------------------------------- ③ OMS 试算

    @Test
    void omsTrial_matchesOmpTrial_andScopeGuarded() throws Exception {
        Fx fx = scenario();
        PricingPlan plan = approvedPlan(fx, "QS-G08-27");
        var scheme = zoneSchemeService.saveScheme(fx.tenantId(), null, "试算分区", "US",
                List.of(new ZoneSchemeService.RowInput("Z2", "90000", "99999")), OP).scheme();
        FreightTemplate template = templateService.save(fx.tenantId(), null,
                new FreightTemplateService.TemplateInput("试算模板", FreightMethod.BAND_TOTAL, WeightUnit.KG,
                        5000, false, scheme.getId(), null, null, null, null, null, null, null, null), OP);
        bandImportService.importBands(fx.tenantId(), FreightBand.OwnerType.TEMPLATE, template.getId(),
                WeightUnit.KG, List.of(new BandImportService.ImportRow(1, new BigDecimal("1"),
                        BandImportService.RowUnit.KG, Map.of("Z2", new BigDecimal("6.5")))), false, OP);
        JsonNode freight = dataOf(mockMvc.perform(post("/api/omp/freight/freights/from-template")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateId\": %d, \"name\": \"试算物流费\", \"channelCode\": \"G08TRL\"}"
                                .formatted(template.getId())))
                .andExpect(status().isOk()));
        // 经本轮新端点挂载（计算面自此可达）
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/freights", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"freightId\": %d}".formatted(freight.path("id").asLong())))
                .andExpect(status().isOk());

        String trialBody = """
                {"customerId": %d, "warehouseId": %d, "channelCode": "G08TRL",
                 "businessDate": "2026-06-15", "actualWeightKg": 0.5, "recipientZip": "90210",
                 "recipientCountry": "US", "qty": 1}
                """.formatted(fx.customer().getId(), fx.warehouseId());

        // OMP 试算基准：0.5kg 落 1kg 段 → 6.5000
        JsonNode ompTrial = dataOf(mockMvc.perform(post("/api/omp/freight/trial")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(trialBody))
                .andExpect(status().isOk()));
        assertAmount("6.5", ompTrial.path("freightTotal"));
        assertAmount("6.5", ompTrial.path("total"));

        // OMS 试算：同值（与实扣同源，TC-WP08-027 三方一致口径）
        JsonNode omsTrial = dataOf(mockMvc.perform(post("/api/oms/billing/trial")
                        .param("account", fx.account())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(trialBody))
                .andExpect(status().isOk()));
        assertAmount("6.5", omsTrial.path("freightTotal"));
        assertAmount("6.5", omsTrial.path("total"));

        // 他人客户 → 403 FORBIDDEN（只能试算本客户）
        Fx other = scenario();
        String foreignBody = trialBody.replace(
                "\"customerId\": " + fx.customer().getId(), "\"customerId\": " + other.customer().getId());
        mockMvc.perform(post("/api/oms/billing/trial")
                        .param("account", fx.account())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(foreignBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 账号不存在 → 404 ACCOUNT_NOT_FOUND
        mockMvc.perform(post("/api/oms/billing/trial")
                        .param("account", "no-such-account")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(trialBody))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));

        // channelCode 省略 → 400 信封（DTO 校验）
        mockMvc.perform(post("/api/oms/billing/trial")
                        .param("account", fx.account())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\": %d, \"warehouseId\": %d, \"businessDate\": \"2026-06-15\","
                                .formatted(fx.customer().getId(), fx.warehouseId())
                                + " \"actualWeightKg\": 0.5, \"qty\": 1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // ---------------------------------------------------------- ④ 逐箱事实试算（盘点 A12）

    @Test
    void trial_boxWeightsLb_eligibleBoxQtyCounted() throws Exception {
        Fx fx = scenario();
        PricingPlan plan = approvedPlan(fx, "QS-G08-A12");
        // 出库合格箱费：单箱 ≤50lb（含等于）2/箱，全部渠道
        JsonNode feeItem = dataOf(mockMvc.perform(post("/api/omp/fee-items")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"A12合格箱费","category":"OUTBOUND_OPERATION",
                                 "calcVariable":"ELIGIBLE_BOX_QTY","pricingMode":"PER_UNIT",
                                 "boxWeightLimitLb":50,"applicableChannels":["ALL_CHANNELS"],
                                 "rules":[{"conditions":[],"tiers":[{"rangeFrom":null,"rangeTo":null,"unitPrice":2}]}]}
                                """))
                .andExpect(status().isOk()));
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/fee-items", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"feeItemId\": %d, \"confirmed\": true}"
                                .formatted(feeItem.path("id").asLong())))
                .andExpect(status().isOk());

        String base = """
                {"customerId": %d, "warehouseId": %d, "channelCode": "G08A12",
                 "businessDate": "2026-06-15", "actualWeightKg": 63.5, "qty": 3%s}
                """;
        // 省略逐箱事实 → 空箱集，合格箱数 0，操作费 0（与实扣无逐箱事实同口径）
        JsonNode noBoxes = dataOf(mockMvc.perform(post("/api/omp/freight/trial")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(base.formatted(fx.customer().getId(), fx.warehouseId(), "")))
                .andExpect(status().isOk()));
        assertAmount("0", noBoxes.path("operationFeeTotal"));

        // 逐箱 [10, 50, 80]lb → 10/50 两箱合格（含等于上限）× 2 = 4.0000
        String withBoxes = base.formatted(fx.customer().getId(), fx.warehouseId(),
                ", \"boxWeightsLb\": [10, 50, 80]");
        JsonNode ompTrial = dataOf(mockMvc.perform(post("/api/omp/freight/trial")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(withBoxes))
                .andExpect(status().isOk()));
        assertAmount("4", ompTrial.path("operationFeeTotal"));

        // OMS 试算同形态同值
        JsonNode omsTrial = dataOf(mockMvc.perform(post("/api/oms/billing/trial")
                        .param("account", fx.account())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(withBoxes))
                .andExpect(status().isOk()));
        assertAmount("4", omsTrial.path("operationFeeTotal"));

        // 负逐箱重量 → 400 明示，不静默当 0 箱
        mockMvc.perform(post("/api/omp/freight/trial")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(base.formatted(fx.customer().getId(), fx.warehouseId(),
                                ", \"boxWeightsLb\": [10, -1]")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("逐箱重量不能为负")));
    }
}
