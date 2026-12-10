package com.fleexspace.app;

import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMS 退件列表端点 + 客户定界收口·REST 级（契约 OMS v1.0.19）：
 * frontend/README §40 登记两项后端缺口——① OMS 退件无列表端点（集合路径只有
 * POST 建单），real 模式只能 ID 直查；② 详情/lines/申请退货出库为租户维度、
 * 未按客户定界，与 OMS 既有服务端定界口径（入库列表面 §55、异常件面 §60）不一致。
 * 本包：① GET /api/oms/return-orders 客户维度列表——范围由账号归属客户决定
 * （OmsAccountService.getAccount，不接受自报 customerId 扩权），status / 申请状态
 * （requested）/ warehouseId / keyword（docNo、trackingNo 大小写不敏感子串）/
 * 创建时间窗筛选 + 服务端分页，只回单头（明细行仍走 lines 端点）；
 * ② 详情/lines/申请三端点同步收口——他人客户退件单一律 404「退件单不存在」
 * 不泄露存在性；申请动作定界先于业务守卫（他人非 FBA 单回 404 而非 400），
 * 既有守卫口径（非 FBA 400 原文）不变。
 * 造景走服务层，断言只走 REST。
 */
@AutoConfigureMockMvc
class OmsReturnListScopeTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "ort-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    ReturnService returnService;

    private record Fx(long tenantId, Warehouse w1, Warehouse w2,
                      Customer custA, Customer custB, String accountA, String accountB,
                      Product prodA) {
    }

    private record Orders(ReturnOrder a1, ReturnOrder a2, ReturnOrder a3,
                          ReturnOrder b1, ReturnOrder b2) {
    }

    private Warehouse newWarehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private Customer newCustomer(long tid, int n, String tag, Set<Long> usableWarehouseIds) {
        String account = "ort" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "退件面客户" + tag + n, tag + " Co.", "US", account, "Ort!23456789",
                account + "@example.com", "18900000042", true,
                usableWarehouseIds, account + "@example.com", "18900000042"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private Product newProduct(long tid, long customerId, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(Product.Status.APPROVED);
        return productRepository.save(p);
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-ORT-" + n, "退件面租户" + n, "5PAE").getId();
        Warehouse w1 = newWarehouse(tid, "ORTWH1-" + n);
        Warehouse w2 = newWarehouse(tid, "ORTWH2-" + n);
        Customer custA = newCustomer(tid, n, "A", Set.of(w1.getId(), w2.getId()));
        Customer custB = newCustomer(tid, n, "B", Set.of(w1.getId()));
        Product prodA = newProduct(tid, custA.getId(), "ORT-A1-" + n);
        return new Fx(tid, w1, w2, custA, custB, "ortA" + n, "ortB" + n, prodA);
    }

    private ReturnOrder newReturn(Fx fx, Customer customer, Warehouse warehouse, ReturnOrder.Type type,
                                  String trackingNo, boolean fba, List<ReturnService.LineSpec> lines) {
        return returnService.createReturn(fx.tenantId(), new ReturnService.CreateReturnCommand(
                type, customer.getId(), warehouse.getId(), trackingNo, null, fba, lines), OP);
    }

    /**
     * A 三单：a1 FBA/FORECAST（带 1 行）；a2 FBA/FORECAST 且已申请退货出库；
     * a3 非 FBA（w2）已到仓 RECEIVED。B 两单：b1 非 FBA/FORECAST；b2 FBA/FORECAST。
     */
    private Orders seedOrders(Fx fx) {
        ReturnOrder a1 = newReturn(fx, fx.custA(), fx.w1(), ReturnOrder.Type.BUYER, "ORT-TRK-A1", true,
                List.of(new ReturnService.LineSpec(fx.prodA().getId(), 3)));
        ReturnOrder a2 = newReturn(fx, fx.custA(), fx.w1(), ReturnOrder.Type.BUYER, "ORT-TRK-A2", true,
                List.of());
        returnService.requestReturnOutbound(fx.tenantId(), a2.getId(), OP);
        ReturnOrder a3 = newReturn(fx, fx.custA(), fx.w2(), ReturnOrder.Type.PLATFORM, "ORT-TRK-A3", false,
                List.of());
        returnService.registerArrival(fx.tenantId(), a3.getId(), OP);
        ReturnOrder b1 = newReturn(fx, fx.custB(), fx.w1(), ReturnOrder.Type.BUYER, "ORT-TRK-B1", false,
                List.of());
        ReturnOrder b2 = newReturn(fx, fx.custB(), fx.w1(), ReturnOrder.Type.BUYER, "ORT-TRK-B2", true,
                List.of());
        return new Orders(a1, a2, a3, b1, b2);
    }

    // ---------------------------------------------------------- ① 客户维度列表

    @Test
    void omsReturnList_customerScopeFiltersPaginationAndWindow() throws Exception {
        Fx fx = scenario();
        Orders o = seedOrders(fx);

        // 客户范围：A 只见自己的 3 单（id 降序），B 的单不出现；回单头集（无行级字段）
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(3)))
                .andExpect(jsonPath("$.data.items[0].id").value(o.a3().getId()))
                .andExpect(jsonPath("$.data.items[1].id").value(o.a2().getId()))
                .andExpect(jsonPath("$.data.items[2].id").value(o.a1().getId()))
                .andExpect(jsonPath("$.data.items[0].docNo").value(o.a3().getDocNo()))
                .andExpect(jsonPath("$.data.items[0].customerId").value(fx.custA().getId()))
                .andExpect(jsonPath("$.data.items[0].status").value("RECEIVED"))
                .andExpect(jsonPath("$.data.items[1].returnOutboundRequested").value(true))
                .andExpect(jsonPath("$.data.items[2].returnOutboundRequested").value(false))
                .andExpect(jsonPath("$.data.items[2].trackingNo").value("ORT-TRK-A1"))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(20));
        // B 只见自己的 2 单
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountB()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].id").value(o.b2().getId()))
                .andExpect(jsonPath("$.data.items[1].id").value(o.b1().getId()));

        // status 筛选
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("status", "FORECAST"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("status", "RECEIVED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.a3().getId()));
        // 申请状态筛选
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("requested", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.a2().getId()));
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("requested", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        // 仓库筛选
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA())
                        .param("warehouseId", String.valueOf(fx.w2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.a3().getId()));
        // keyword：trackingNo 大小写不敏感子串 / docNo 子串
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("keyword", "ort-trk-a1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.a1().getId()));
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA())
                        .param("keyword", o.a2().getDocNo().toLowerCase()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(o.a2().getId()));
        // keyword 命中他客户单号也不越界（定界先行）
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("keyword", "ORT-TRK-B1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // 创建时间窗：[from, to] 双闭命中 3；未来窗 0；from 晚于 to 回 400 明示
        String from = Instant.now().minus(1, ChronoUnit.HOURS).toString();
        String to = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("createdFrom", from).param("createdTo", to))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA())
                        .param("createdFrom", Instant.now().plus(1, ChronoUnit.HOURS).toString())
                        .param("createdTo", Instant.now().plus(2, ChronoUnit.HOURS).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("createdFrom", to).param("createdTo", from))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 分页：size=2 两页合集 = 全集、total 恒 3；分页非法回 400
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].id").value(o.a3().getId()));
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(o.a1().getId()));
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 账号不存在 → 404 ACCOUNT_NOT_FOUND
        mockMvc.perform(get("/api/oms/return-orders").header("X-Tenant-Id", fx.tenantId())
                        .param("account", "ortNoSuchAccount"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    // ---------------------------------------------------------- ② 详情/lines 定界

    @Test
    void omsReturnDetailAndLines_customerScoped() throws Exception {
        Fx fx = scenario();
        Orders o = seedOrders(fx);

        // 本客户详情 + 明细行
        mockMvc.perform(get("/api/oms/return-orders/" + o.a1().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(o.a1().getId()))
                .andExpect(jsonPath("$.data.docNo").value(o.a1().getDocNo()))
                .andExpect(jsonPath("$.data.customerId").value(fx.custA().getId()));
        mockMvc.perform(get("/api/oms/return-orders/" + o.a1().getId() + "/lines")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].productId").value(fx.prodA().getId()))
                .andExpect(jsonPath("$.data[0].forecastQty").value(3));

        // 他客户详情/lines → 404 不泄露存在性（原文与不存在同形）
        mockMvc.perform(get("/api/oms/return-orders/" + o.b1().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("退件单不存在: " + o.b1().getId()));
        mockMvc.perform(get("/api/oms/return-orders/" + o.b1().getId() + "/lines")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 不存在 → 404
        mockMvc.perform(get("/api/oms/return-orders/999999999")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(get("/api/oms/return-orders/999999999/lines")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 账号不存在 → 404 ACCOUNT_NOT_FOUND
        mockMvc.perform(get("/api/oms/return-orders/" + o.a1().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", "ortNoSuchAccount"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    // ---------------------------------------------------------- ③ 申请退货出库：定界先于守卫

    @Test
    void omsRequestReturnOutbound_scopeBeforeGuard() throws Exception {
        Fx fx = scenario();
        Orders o = seedOrders(fx);

        // 他人非 FBA 单：定界先行回 404（若守卫先行会回 400）——顺序钉
        mockMvc.perform(post("/api/oms/return-orders/" + o.b1().getId() + "/request-return-outbound")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 他人 FBA 单同样 404
        mockMvc.perform(post("/api/oms/return-orders/" + o.b2().getId() + "/request-return-outbound")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 不存在 → 404
        mockMvc.perform(post("/api/oms/return-orders/999999999/request-return-outbound")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 本人非 FBA 单：既有守卫原文不变回 400
        mockMvc.perform(post("/api/oms/return-orders/" + o.a3().getId() + "/request-return-outbound")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("退货出库仅适用于 FBA 退件"));
        // 本人 FBA 单：申请成功置标记
        mockMvc.perform(post("/api/oms/return-orders/" + o.a1().getId() + "/request-return-outbound")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(o.a1().getId()))
                .andExpect(jsonPath("$.data.returnOutboundRequested").value(true));
    }
}
