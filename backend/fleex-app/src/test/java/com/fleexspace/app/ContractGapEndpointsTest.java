package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 联调轮契约缺口补齐·REST 级（frontend/README §16.3 缺口 2/3 + OMP 客户列表分页）：
 * ① GET /api/oms/outbound-orders（契约 OMS v1.0.2；v1.0.19 起行为视图行
 *    {order, waveCode}）：客户维度由账号归属定，状态可筛选；
 * ② GET /api/wms/outbound-orders（契约 WMS v1.0.3）：按仓台账，已出库取 status=SHIPPED；
 * ③ GET /api/omp/customers 分页变体（契约 OMP v1.0.4）：page/size 成对才分页，
 *    不带参数仍回全量数组（前端现行接法不破）。
 * 出库单状态为直写状态位造景：本类验列表端点的范围/筛选/分页语义，状态机由主链测试钉死。
 */
@AutoConfigureMockMvc
class ContractGapEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "gap-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    OutboundOrderRepository outboundOrderRepository;

    private record Fx(long tenantId, long warehouseId, Customer customer, Product sku) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-GAP-" + n, "缺口租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("GAPWH" + n);
        w.setName("缺口仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        String account = "gapcust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "缺口客户" + n, "Gap Co.", "US", account, "Gap!234567",
                account + "@example.com", "18900000007", true,
                Set.of(w.getId()), account + "@example.com", "18900000007"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customer.getId());
        p.setSku("GAP-SKU-" + n);
        p.setName("缺口产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p = productRepository.save(p);
        return new Fx(tid, w.getId(), customer, p);
    }

    private Customer newCustomer(long tid, int n, String tag) {
        String account = "gap" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "分页客户" + tag + n, "Page Co.", "US", account, "Gap!234567",
                account + "@example.com", "18900000008", true,
                Set.of(), account + "@example.com", "18900000008"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private long createOutboundViaRest(Fx fx) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"USPS","channelType":"WAREHOUSE_LABEL",
                 "recipientName":"Tom","recipientCountry":"US","recipientState":"CA","recipientCity":"Los Angeles",
                 "recipientAddress":"1 Main St","recipientZip":"90001","currency":"USD",
                 "lines":[{"productId":%d,"qty":1}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), fx.sku().getId());
        String resp = mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(resp.replaceAll(".*\"id\":(\\d+).*", "$1"));
    }

    // ---------------------------------------------------------- ① OMS 出库单列表

    @Test
    void omsOutboundOrders_list_scopedByAccount_withStatusFilter() throws Exception {
        Fx fx = scenario();
        long orderId = createOutboundViaRest(fx);

        // 无筛选：本客户列表含刚建的单，且全部行 customerId = 本客户
        // （v1.0.19 起行为视图行 {order, waveCode}，路径随形状走 order.*，断言口径不变）
        mockMvc.perform(get("/api/oms/outbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data[?(@.order.id==" + orderId + ")]").exists())
                .andExpect(jsonPath("$.data[*].order.customerId", everyItem(is(fx.customer().getId().intValue()))));

        // 状态筛选命中 / 不命中
        mockMvc.perform(get("/api/oms/outbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .param("status", "PENDING_SUBMIT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.order.id==" + orderId + ")]").exists());
        mockMvc.perform(get("/api/oms/outbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .param("status", "SHIPPED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.order.id==" + orderId + ")]").doesNotExist());

        // 他租户账号在本租户视角不存在：404 + ACCOUNT_NOT_FOUND
        mockMvc.perform(get("/api/oms/outbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", "no-such-account"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    // ---------------------------------------------------------- ② WMS 已出库列表

    @Test
    void wmsOutboundOrders_list_shippedTabCaliber() throws Exception {
        Fx fx = scenario();
        long orderId = createOutboundViaRest(fx);
        OutboundOrder order = outboundOrderRepository.findByTenantIdAndId(fx.tenantId(), orderId).orElseThrow();
        order.setOmsStatus(OutboundOrder.OmsStatus.SHIPPED);
        order.setWmsStatus(OutboundOrder.WmsStatus.SHIPPED);
        outboundOrderRepository.save(order);

        // 已出库页签：status=SHIPPED 命中（视图结构与队列同构：order + customerDisabled）
        mockMvc.perform(get("/api/wms/outbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("status", "SHIPPED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data[?(@.order.id==" + orderId + ")]").exists())
                .andExpect(jsonPath("$.data[?(@.order.id==" + orderId + ")].customerDisabled").value(false));

        // 在途筛选不含已出库单；无筛选台账含之
        mockMvc.perform(get("/api/wms/outbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.order.id==" + orderId + ")]").doesNotExist());
        mockMvc.perform(get("/api/wms/outbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.order.id==" + orderId + ")]").exists());

        // 他仓视角：台账为空
        mockMvc.perform(get("/api/wms/outbound-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", "999999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    // ---------------------------------------------------------- ③ OMP 客户列表分页

    @Test
    void ompCustomers_pagination_withBackwardCompatibleDefault() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-GAPP-" + n, "分页租户" + n, "5PAE").getId();
        newCustomer(tid, n, "a");
        newCustomer(tid, n, "b");
        newCustomer(tid, n, "c");

        // 向后兼容：不带分页参数仍回全量数组（前端现行接法）
        mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.length()").value(3));

        // 分页变体：{items, total, page, size}，total 为同口径总数
        mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", tid)
                        .param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(2));
        mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", tid)
                        .param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.total").value(3));

        // 越界页：空页但 total 不变，不报错
        mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", tid)
                        .param("page", "5").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(0))
                .andExpect(jsonPath("$.data.total").value(3));

        // 非法参数：400 + VALIDATION_FAILED 明示
        mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", tid)
                        .param("page", "0").param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 租户隔离：他租户 total=0
        long otherTid = tenantService.createTenant("T-GAPP-X" + n, "分页他租户" + n, "5PAE").getId();
        mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", otherTid)
                        .param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }
}
