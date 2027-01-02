package com.fleexspace.app;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightZoneRow;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.service.InboundService;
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
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningEventService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 联调轮 REST 级冒烟（2026-12-07）：三端关键端点以真实 HTTP 语义（MockMvc）验证，
 * 夹具经正式服务层装配（与 DevSeedRunner / WP-09 锚点同源构成：QS 式方案）。
 * 本类是联调冒烟，不是领星证据用例库条目——D0007 两错误码的服务层口径由
 * TC-WP06-003/004（SubmitTrialGateTest）钉死，本类验其 REST 端到端透传与金额明示。
 */
@AutoConfigureMockMvc
class IntegrationSmokeTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "smoke-op";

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
    CustomerCreditService creditService;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    PricingPlanService planService;
    @Autowired
    FeeItemService feeItemService;
    @Autowired
    FreightRepository freightRepository;
    @Autowired
    FreightZoneRowRepository zoneRowRepository;
    @Autowired
    FreightBandRepository bandRepository;
    @Autowired
    PlanFreightRepository planFreightRepository;
    @Autowired
    InventoryService inventoryService;
    @Autowired
    InboundService inboundService;
    @Autowired
    WarningEventService warningEventService;

    // ------------------------------------------------------------ 夹具

    private record Fx(long tenantId, long warehouseId, long locationId, Customer customer,
                      Product sku, Product heavy) {
    }

    /** QS 式场景：仓 + 客户（余额/授信/可选限制）+ 两产品 + 已审核方案 + 库存。 */
    private Fx scenario(String balance, String credit, String orderLimit) {
        int n = SEQ.incrementAndGet();
        Tenant tenant = tenantService.createTenant("T-SMOKE-" + n, "冒烟租户" + n, "5PAE");
        long tid = tenant.getId();

        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("SMKWH" + n);
        w.setName("冒烟仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setAddress("LA");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone zp = new Zone();
        zp.setTenantId(tid);
        zp.setWarehouseId(w.getId());
        zp.setCode("SMKZP" + n);
        zp.setType(Zone.ZoneType.POSITIVE);
        zp.setEnabled(true);
        zp = zoneRepository.save(zp);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zp.getId());
        loc.setCode("SMKW01");
        loc.setEnabled(true);
        loc = locationRepository.save(loc);

        String account = "smkcust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "冒烟客户" + n, "Smoke Co.", "US", account, "Smoke!2345",
                account + "@example.com", "18900000003", true,
                Set.of(w.getId()), account + "@example.com", "18900000003"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        if (balance != null) {
            customerService.updateBalance(tid, customer.getId(), "USD", bd(balance), OP);
        }
        if (credit != null) {
            creditService.setCreditLimit(tid, customer.getId(), "USD", bd(credit),
                    LocalDate.of(2027, 12, 31), OP);
        }
        if (orderLimit != null) {
            customerService.updateOrderLimitAmount(tid, customer.getId(), bd(orderLimit), OP);
        }

        Product sku = saveProduct(tid, customer.getId(), "SMK-SKU-001", "0.5", "10", "8", "5");
        Product heavy = saveProduct(tid, customer.getId(), "SMK-SKU-HEAVY", "35", "50", "40", "30");
        buildQsPlan(tid, customer.getId(), w.getId(), "SMK-QS-" + n);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(customer.getId(), w.getId(),
                sku.getId(), loc.getId(), LocalDate.now(), null, Inventory.Quality.POSITIVE, 20, "SEED", "SMK-1"), OP);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(customer.getId(), w.getId(),
                heavy.getId(), loc.getId(), LocalDate.now(), null, Inventory.Quality.POSITIVE, 10, "SEED", "SMK-2"), OP);
        return new Fx(tid, w.getId(), loc.getId(), customer, sku, heavy);
    }

    private Product saveProduct(long tid, long customerId, String sku, String weightKg,
                                String l, String w, String h) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setName(sku + "产品");
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p.setWeightKg(bd(weightKg));
        p.setLengthCm(bd(l));
        p.setWidthCm(bd(w));
        p.setHeightCm(bd(h));
        return productRepository.save(p);
    }

    private void buildQsPlan(long tid, long customerId, long warehouseId, String code) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(code);
        plan.setName(code + "方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(customerId);
        plan.setWarehouseId(warehouseId);
        plan.setCurrency("USD");
        // 相对日期有效期（深挖九十轮附带修复跨年夹具腐烂）
        plan.setValidFrom(LocalDate.now().minusYears(1));
        plan.setValidTo(LocalDate.now().plusYears(5));
        plan.setFuelPct(bd("10"));
        plan = planService.createPlan(tid, plan, OP);
        plan = planService.approvePlan(tid, plan.getId(), OP);

        FeeItem opFee = new FeeItem();
        opFee.setName("出库操作费");
        opFee.setCategory(FeeItem.Category.OUTBOUND_OPERATION);
        opFee.setCalcVariable(FeeItem.CalcVariable.QTY);
        opFee.setApplicableChannels(Set.of(FeeItem.ALL_CHANNELS));
        opFee = feeItemService.createFeeItem(tid, opFee,
                List.of(new FeeItemService.RuleDraft(List.of(),
                        List.of(new FeeItemService.TierDraft(null, null, bd("1"))))), OP);
        planService.attachFeeItem(tid, plan.getId(), opFee.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OP);

        Freight f = new Freight();
        f.setTenantId(tid);
        f.setName("SMK物流费");
        f.setChannelCode("USPS");
        f.setMethod(FreightMethod.BAND_TOTAL);
        f.setUnitSystem(WeightUnit.KG);
        f.setDivisor(5000);
        f.setOverageUnitPrice(bd("2"));
        f.setOverageMaxWeight(bd("70"));
        f.setCreatedBy(OP);
        f.setUpdatedBy(OP);
        f = freightRepository.save(f);
        PlanFreight link = new PlanFreight();
        link.setTenantId(tid);
        link.setPlanId(plan.getId());
        link.setFreightId(f.getId());
        link.setCreatedBy(OP);
        link.setUpdatedBy(OP);
        planFreightRepository.save(link);
        FreightZoneRow row = new FreightZoneRow();
        row.setTenantId(tid);
        row.setFreightId(f.getId());
        row.setZoneCode("Z1");
        row.setZipFrom("90000");
        row.setZipTo("99999");
        row.setCreatedBy(OP);
        row.setUpdatedBy(OP);
        zoneRowRepository.save(row);
        for (String[] band : new String[][]{{"1", "5"}, {"5", "8"}, {"10", "12"}, {"30", "20"}}) {
            FreightBand b = new FreightBand();
            b.setTenantId(tid);
            b.setOwnerType(FreightBand.OwnerType.FREIGHT);
            b.setOwnerId(f.getId());
            b.setZoneCode("Z1");
            b.setEndWeight(bd(band[0]));
            b.setPrice(bd(band[1]));
            b.setCreatedBy(OP);
            b.setUpdatedBy(OP);
            bandRepository.save(b);
        }
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private String createOutbound(Fx fx, long productId, int qty) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"USPS","channelType":"WAREHOUSE_LABEL",
                 "recipientName":"Tom","recipientCountry":"US","recipientState":"CA","recipientCity":"Los Angeles",
                 "recipientAddress":"1 Main St","recipientZip":"90210","currency":"USD",
                 "lines":[{"productId":%d,"qty":%d}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), productId, qty);
        String resp = mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString();
        return resp.replaceAll(".*\"id\":(\\d+).*", "$1");
    }

    // ------------------------------------------------------------ 用例

    @Test
    void ompCustomers_listAndDetail() throws Exception {
        Fx fx = scenario(null, null, null);
        mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data[?(@.id==" + fx.customer().getId() + ")].code")
                        .value(fx.customer().getCode()));
        mockMvc.perform(get("/api/omp/customers/" + fx.customer().getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(fx.customer().getId()))
                .andExpect(jsonPath("$.data.code").value(fx.customer().getCode()));
    }

    @Test
    void ompWarnings_listAndHandle() throws Exception {
        Fx fx = scenario("100", null, null);
        var event = warningEventService.record(fx.tenantId(), "BALANCE", fx.customer().getId(),
                "[USD] 冒烟预警");
        mockMvc.perform(get("/api/omp/warnings").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("handled", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id==" + event.getId() + ")].warningType").value("BALANCE"));
        mockMvc.perform(post("/api/omp/warnings/" + event.getId() + "/handle")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.handled").value(true));
    }

    @Test
    void omsOutbound_createSubmitSuccess_andWmsQueueContainsIt() throws Exception {
        Fx fx = scenario("100", "50", "100");
        String orderId = createOutbound(fx, fx.sku().getId(), 1);
        mockMvc.perform(post("/api/oms/outbound-orders/" + orderId + "/submit")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("SUBMITTED"));
        mockMvc.perform(get("/api/wms/outbound-orders/processing-queue")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.order.id==" + orderId + ")]").exists());
    }

    /** D0007 端到端①：试算 34 > 可下单 10 → ORDERABLE_INSUFFICIENT，文案明示两金额（REST 透传）。 */
    @Test
    void d0007_orderableInsufficient_viaRest() throws Exception {
        Fx fx = scenario("10", null, null);
        String orderId = createOutbound(fx, fx.heavy().getId(), 1);
        mockMvc.perform(post("/api/oms/outbound-orders/" + orderId + "/submit")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ORDERABLE_INSUFFICIENT"))
                .andExpect(jsonPath("$.message", containsString("34")))
                .andExpect(jsonPath("$.message", containsString("10")));
    }

    /** D0007 端到端②：试算 6.5 > 限制 5 → ORDER_LIMIT_EXCEEDED，文案明示试算金额（REST 透传）。 */
    @Test
    void d0007_orderLimitExceeded_viaRest() throws Exception {
        Fx fx = scenario("1000", null, "5");
        String orderId = createOutbound(fx, fx.sku().getId(), 1);
        mockMvc.perform(post("/api/oms/outbound-orders/" + orderId + "/submit")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ORDER_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.message", containsString("6.5")));
    }

    /** WMS 入库单列表（契约 v1.0.2 新端点）：按仓列出 + 状态筛选。 */
    @Test
    void wmsInboundOrders_listAndStatusFilter() throws Exception {
        Fx fx = scenario(null, null, null);
        InboundOrder inbound = inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                fx.customer().getId(), fx.warehouseId(), InboundOrder.ArrivalType.CARTON, "SMK-TRK-1", null,
                List.of(new InboundService.LineSpec(fx.sku().getId(), 5))), OP);
        inboundService.submit(fx.tenantId(), inbound.getId(), OP);

        mockMvc.perform(get("/api/wms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id==" + inbound.getId() + ")].status").value("PENDING_REVIEW"));
        mockMvc.perform(get("/api/wms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("status", "PENDING_REVIEW"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id==" + inbound.getId() + ")]").exists());
        mockMvc.perform(get("/api/wms/inbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("status", "COMPLETED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id==" + inbound.getId() + ")]").doesNotExist());
    }
}
