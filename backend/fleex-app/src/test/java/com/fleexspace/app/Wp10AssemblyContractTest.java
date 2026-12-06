package com.fleexspace.app;

import com.fleexspace.app.config.ScheduledJobs;
import com.fleexspace.billing.service.AsyncTaskExecutor;
import com.fleexspace.billing.service.BillService;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.ProductService;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.outbound.domain.ChannelCoverage;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * WP-10 装配与契约冒烟：全模块 Bean 装配完整、任务中心异步执行器走线程池、调度默认关；
 * 三端各一条主链路径 + 权限/口径拒绝路径经 MockMvc 验证（契约与实现一致性的最低门槛）。
 */
@AutoConfigureMockMvc
class Wp10AssemblyContractTest extends AbstractIntegrationTest {

    @Autowired
    ApplicationContext context;
    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseService warehouseService;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductService productService;
    @Autowired
    InventoryService inventoryService;
    @Autowired
    CustomerRepository customerRepository;
    @Autowired
    ChannelCoverageRepository coverageRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();

    // ---------------------------------------------------------- 装配

    @Test
    void assembly_allBusinessModuleBeansPresent() {
        // 六大业务域 + 三端控制器所在模块的代表 Bean 均在同一上下文中装配成功（无冲突、无缺失）
        context.getBean(PricingPlanService.class);
        context.getBean(BillService.class);
        context.getBean(InboundService.class);
        context.getBean(OutboundService.class);
        context.getBean(InventoryService.class);
        context.getBean(CustomerService.class);
        context.getBean(TenantService.class);
    }

    @Test
    void assembly_asyncExecutorIsPooled_andSchedulingOffByDefault() {
        AsyncTaskExecutor executor = context.getBean(AsyncTaskExecutor.class);
        assertTrue(executor.isPooled(), "应用装配下任务中心执行器必须走 fleexTaskExecutor 线程池");
        // 调度主开关默认关：ScheduledJobs 不装配（部署环境以 FLEEX_SCHEDULING_ENABLED=true 打开）
        assertTrue(context.getBeansOfType(ScheduledJobs.class).isEmpty(),
                "默认配置下认领到期等调度任务不得装配");
    }

    @Test
    void asyncExecutor_jobRunsOnPoolThread() {
        AsyncTaskExecutor executor = context.getBean(AsyncTaskExecutor.class);
        AtomicReference<String> threadName = new AtomicReference<>();
        executor.submit(() -> {
            threadName.set(Thread.currentThread().getName());
            return null;
        }).join();
        assertTrue(threadName.get() != null && threadName.get().startsWith("fleex-task-"),
                "任务应在 fleex-task-* 线程执行，实际: " + threadName.get());
    }

    // ---------------------------------------------------------- OMP 主链 + F14 拒绝

    @Test
    void omp_pricingPlan_createAndApprove_viaRest() throws Exception {
        Fixture fx = fixture("OMP");
        String body = """
                {"code":"W10-PLAN-%d","name":"WP10冒烟方案","type":"RECEIVABLE","customerId":%d,
                 "warehouseId":%d,"currency":"USD","validFrom":"%s","validTo":"%s","fuelPct":10}
                """.formatted(fx.n(), fx.customer().getId(), fx.warehouse().getId(),
                LocalDate.now().minusDays(1), LocalDate.now().plusYears(1));
        MvcResult created = mockMvc.perform(post("/api/omp/pricing-plans")
                        .header("X-Tenant-Id", fx.tenant().getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andReturn();
        long planId = ((Number) com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.data.id")).longValue();
        mockMvc.perform(post("/api/omp/pricing-plans/" + planId + "/approve")
                        .header("X-Tenant-Id", fx.tenant().getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
    }

    @Test
    void omp_feeItem_emptyChannels_rejectedWithF14Message() throws Exception {
        Fixture fx = fixture("F14");
        String body = """
                {"name":"W10空渠道费用项","category":"OUTBOUND_OPERATION","calcVariable":"QTY",
                 "pricingMode":"PER_UNIT","applicableChannels":[],"rules":[]}
                """;
        mockMvc.perform(post("/api/omp/fee-items")
                        .header("X-Tenant-Id", fx.tenant().getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("适用渠道不能为空")));
    }

    // ---------------------------------------------------------- OMS 拒绝路径（批次 S + D0007）

    @Test
    void oms_outboundCreate_forAnotherCustomer_forbidden() throws Exception {
        Fixture fx = fixture("DENY");
        Customer other = customerService.createCustomer(fx.tenant().getId(),
                new CustomerService.CreateCustomerCommand("他人客户", "公司", "US", "w10-other-" + fx.n(),
                        "Init#9kQ2x", "o@example.com", "13800004444", true, Set.of(), null, null), "op");
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"W10CH","channelType":"WAREHOUSE_LABEL",
                 "recipientZip":"90210","currency":"USD","addressType":"RESIDENTIAL",
                 "lines":[{"productId":%d,"qty":1}]}
                """.formatted(other.getId(), fx.warehouse().getId(), fx.product().getId());
        mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenant().getId())
                        .param("account", fx.adminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void oms_outboundSubmit_zeroOrderable_blockedWithOrderableInsufficient() throws Exception {
        Fixture fx = fixture("GATE");
        // 方案：出库操作费 $2/件（渠道 W10CH），客户余额 0 / 授信 0 → 提交试算 2 > 可下单 0
        long planId = createPlanWithOutboundFee(fx);
        assertTrue(planId > 0);
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"W10CH","channelType":"WAREHOUSE_LABEL",
                 "recipientName":"R","recipientCountry":"US","recipientZip":"90210","currency":"USD",
                 "addressType":"RESIDENTIAL","lines":[{"productId":%d,"qty":1}]}
                """.formatted(fx.customer().getId(), fx.warehouse().getId(), fx.product().getId());
        MvcResult created = mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenant().getId())
                        .param("account", fx.adminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.addressType").value("RESIDENTIAL"))
                .andReturn();
        long orderId = ((Number) com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.data.id")).longValue();
        mockMvc.perform(post("/api/oms/outbound-orders/" + orderId + "/submit")
                        .header("X-Tenant-Id", fx.tenant().getId())
                        .param("account", fx.adminAccount()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ORDERABLE_INSUFFICIENT"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("可下单金额不足")));
    }

    @Test
    void oms_outboundSubmit_trialOverOrderLimit_blockedWithOrderLimitExceeded() throws Exception {
        Fixture fx = fixture("LIMIT");
        // 方案：出库操作费 $2/件（渠道 W10CH），本单试算 = 2；余额 100 使可下单覆盖试算（不触发 ORDERABLE 门），
        // 限制下单金额设 1（0 < 1 < 试算 2）→ 提交在试算门被限额拦截（D0007 / TC-WP06-004 提交侧的 REST 信封透传，
        // 与上一例 ORDERABLE_INSUFFICIENT 同型；服务层逐值断言见 SubmitTrialGateTest）
        createPlanWithOutboundFee(fx);
        Customer customer = customerRepository.findByTenantIdAndId(fx.tenant().getId(), fx.customer().getId())
                .orElseThrow();
        customer.getBalances().put("USD", new BigDecimal("100"));
        customerRepository.save(customer);
        customerService.updateOrderLimitAmount(fx.tenant().getId(), fx.customer().getId(),
                new BigDecimal("1"), "op");
        // 覆盖段：渠道 W10CH 覆盖 90210——否则提交先落分区/称重校验异常，到不了试算门
        ChannelCoverage coverage = new ChannelCoverage();
        coverage.setTenantId(fx.tenant().getId());
        coverage.setChannelCode("W10CH");
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(new BigDecimal("100"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy("op");
        coverage.setUpdatedBy("op");
        coverageRepository.save(coverage);
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"W10CH","channelType":"WAREHOUSE_LABEL",
                 "recipientName":"R","recipientCountry":"US","recipientZip":"90210","currency":"USD",
                 "addressType":"RESIDENTIAL","lines":[{"productId":%d,"qty":1}]}
                """.formatted(fx.customer().getId(), fx.warehouse().getId(), fx.product().getId());
        MvcResult created = mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenant().getId())
                        .param("account", fx.adminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        long orderId = ((Number) com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.data.id")).longValue();
        mockMvc.perform(post("/api/oms/outbound-orders/" + orderId + "/submit")
                        .header("X-Tenant-Id", fx.tenant().getId())
                        .param("account", fx.adminAccount()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ORDER_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("超过限制下单金额")));
    }

    // ---------------------------------------------------------- WMS 主链（库存查询 + 到仓扫描）

    @Test
    void wms_stockQueryAndArrivalScan_viaRest() throws Exception {
        Fixture fx = fixture("WMS");
        mockMvc.perform(get("/api/wms/inventory/stock")
                        .header("X-Tenant-Id", fx.tenant().getId())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("warehouseId", String.valueOf(fx.warehouse().getId()))
                        .param("productId", String.valueOf(fx.product().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(10))
                .andExpect(jsonPath("$.data.available").value(10));
        mockMvc.perform(post("/api/wms/arrival-scans")
                        .header("X-Tenant-Id", fx.tenant().getId())
                        .param("warehouseId", String.valueOf(fx.warehouse().getId()))
                        .param("barcode", "UNKNOWN-W10-" + fx.n()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.found").value(false));
    }

    // ---------------------------------------------------------- 夹具

    private record Fixture(int n, Tenant tenant, Warehouse warehouse, Customer customer, String adminAccount,
                           Product product) {
    }

    private Fixture fixture(String tag) {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-W10-" + tag + "-" + n, "WP10租户" + tag + n, "5PAE");
        Long tid = t.getId();
        Warehouse w = warehouseService.createWarehouse(tid, "W10" + tag + n, "WP10仓", "USD", "UTC", null, "op");
        Zone zone = warehouseService.createZone(tid, w.getId(), "ZQ" + tag + n, Zone.ZoneType.POSITIVE, "op");
        Location loc = warehouseService.createLocation(tid, zone.getId(), "KW" + tag + n, false, "op");
        String admin = "w10-admin-" + tag.toLowerCase() + "-" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "WP10客户" + tag, "公司", "US", admin, "Init#9kQ2x", admin + "@example.com", "13800004444",
                true, Set.of(w.getId()), null, null), "op");
        Product p = productService.createProduct(tid, c.getId(), new ProductService.CreateProductCommand(
                "W10-SKU-" + tag + "-" + n, "BAR-W10-" + tag + "-" + n, "WP10产品",
                new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("5"),
                new BigDecimal("0.5"), new BigDecimal("10"), "CN", "普通货"), "op");
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                c.getId(), w.getId(), p.getId(), loc.getId(), LocalDate.now(), null,
                Inventory.Quality.POSITIVE, 10, "INBOUND", "IN-W10-" + tag + "-" + n), "op");
        return new Fixture(n, t, w, c, admin, p);
    }

    /** 经 OMP REST 建费用项 + 方案 + 挂项 + 审核，返回方案 id（同时覆盖 OMP 计费主链）。 */
    private long createPlanWithOutboundFee(Fixture fx) throws Exception {
        Long tid = fx.tenant().getId();
        String feeItem = """
                {"name":"W10出库操作费","category":"OUTBOUND_OPERATION","calcVariable":"QTY",
                 "pricingMode":"PER_UNIT","applicableChannels":["W10CH"],
                 "rules":[{"conditions":[],"tiers":[{"rangeFrom":0,"rangeTo":null,"unitPrice":2}]}]}
                """;
        MvcResult feeCreated = mockMvc.perform(post("/api/omp/fee-items")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(feeItem))
                .andExpect(status().isOk())
                .andReturn();
        long feeItemId = ((Number) com.jayway.jsonpath.JsonPath.read(
                feeCreated.getResponse().getContentAsString(), "$.data.id")).longValue();
        String plan = """
                {"code":"W10-GATE-%d","name":"WP10门槛方案","type":"RECEIVABLE","customerId":%d,
                 "warehouseId":%d,"currency":"USD","validFrom":"%s","validTo":"%s"}
                """.formatted(fx.n(), fx.customer().getId(), fx.warehouse().getId(),
                LocalDate.now().minusDays(1), LocalDate.now().plusYears(1));
        MvcResult planCreated = mockMvc.perform(post("/api/omp/pricing-plans")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(plan))
                .andExpect(status().isOk())
                .andReturn();
        long planId = ((Number) com.jayway.jsonpath.JsonPath.read(planCreated.getResponse().getContentAsString(), "$.data.id")).longValue();
        mockMvc.perform(post("/api/omp/pricing-plans/" + planId + "/fee-items")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"feeItemId\":" + feeItemId + ",\"confirmed\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/omp/pricing-plans/" + planId + "/approve")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
        return planId;
    }
}
