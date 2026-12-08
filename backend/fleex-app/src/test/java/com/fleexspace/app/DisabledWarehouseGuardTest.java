package com.fleexspace.app;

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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 停用仓服务端守卫（TC-WP02-001 服务端腿，总控裁定 2026-12-08）：
 * B9 探针实测停用仓经 OMS 建入库单回 200 建单成功——本包在服务层补守卫，
 * 同簇四入口（入库 / 出库 / 转运 / 人工建退件）同口径：停用仓一律回 400
 * WAREHOUSE_DISABLED + 仓库代码原文；仓库不存在回 404。
 * 服务商退件系统归类（classifyProviderReturn）刻意不拦：包裹已物理到仓，
 * 归类是其唯一落点（异常必有落点），本类以服务层断言钉死该例外不被误伤。
 */
@AutoConfigureMockMvc
class DisabledWarehouseGuardTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "dwg-op";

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
    ReturnService returnService;

    private record Fx(long tenantId, Warehouse warehouse, Customer customer, Product product) {
    }

    private Fx fixture() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-DWG-" + n, "停用仓守卫租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("DWGWH-" + n);
        w.setName("守卫仓" + n);
        w.setCurrency("USD");
        w.setTimezone("UTC");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "守卫客户", "Co.", "US", "dwgcust" + n, "Init#9kQ2x",
                "dwg" + n + "@example.com", "13800016666", true, Set.of(w.getId()),
                "dwg" + n + "@example.com", "13800016666"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("DWG-SKU-" + n);
        p.setName("守卫产品");
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p = productRepository.save(p);
        return new Fx(tid, w, c, p);
    }

    private ResultActions createInbound(Fx f, long warehouseId) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"trackingNo":"TRK-DWG",
                 "lines":[{"productId":%d,"forecastQty":5}]}
                """.formatted(f.customer().getId(), warehouseId, f.product().getId());
        return mockMvc.perform(post("/api/oms/inbound-orders")
                .header("X-Tenant-Id", f.tenantId())
                .param("account", f.customer().getAdminAccount())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions createOutbound(Fx f, long warehouseId) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"DHL","recipientName":"Ann",
                 "recipientCountry":"US","lines":[{"productId":%d,"qty":1}]}
                """.formatted(f.customer().getId(), warehouseId, f.product().getId());
        return mockMvc.perform(post("/api/oms/outbound-orders")
                .header("X-Tenant-Id", f.tenantId())
                .param("account", f.customer().getAdminAccount())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions createTransshipment(Fx f, long warehouseId) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"destinationType":"FBA","attachmentCount":1,
                 "lines":[{"productId":%d,"boxWeightsKg":[2.5]}]}
                """.formatted(f.customer().getId(), warehouseId, f.product().getId());
        return mockMvc.perform(post("/api/oms/transshipment-orders")
                .header("X-Tenant-Id", f.tenantId())
                .param("account", f.customer().getAdminAccount())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions createReturn(Fx f, long warehouseId) throws Exception {
        String body = """
                {"type":"BUYER","customerId":%d,"warehouseId":%d,"trackingNo":"RTN-DWG",
                 "lines":[{"productId":%d,"forecastQty":1}]}
                """.formatted(f.customer().getId(), warehouseId, f.product().getId());
        return mockMvc.perform(post("/api/oms/return-orders")
                .header("X-Tenant-Id", f.tenantId())
                .param("account", f.customer().getAdminAccount())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Test
    void disabledWarehouse_blocksAllFourCreatePaths_enabledWarehousePasses() throws Exception {
        Fx f = fixture();
        long wid = f.warehouse().getId();

        // 启用仓：四入口全部建单成功（守卫不误伤正常路径）
        createInbound(f, wid).andExpect(status().isOk());
        createOutbound(f, wid).andExpect(status().isOk());
        createTransshipment(f, wid).andExpect(status().isOk());
        createReturn(f, wid).andExpect(status().isOk());

        // 停用仓
        Warehouse w = f.warehouse();
        w.setEnabled(false);
        warehouseRepository.save(w);

        // 四入口同口径拦截：400 + WAREHOUSE_DISABLED + 文案含仓库代码
        for (ResultActions call : List.of(
                createInbound(f, wid), createOutbound(f, wid),
                createTransshipment(f, wid), createReturn(f, wid))) {
            call.andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("WAREHOUSE_DISABLED"))
                    .andExpect(jsonPath("$.message").value(
                            org.hamcrest.Matchers.containsString(f.warehouse().getCode())));
        }

        // 仓库不存在 → 404 NOT_FOUND（与停用区分）
        createInbound(f, 99999999L)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        // 例外不误伤：服务商退件系统归类对停用仓仍可落点（包裹已物理到仓）
        var classified = returnService.classifyProviderReturn(f.tenantId(), f.customer().getId(), wid,
                "RTN-PROVIDER-DWG",
                List.of(new ReturnService.LineSpec(f.product().getId(), 1)), OP);
        assertThat(classified.getId()).isNotNull();
        assertThat(classified.getWarehouseId()).isEqualTo(wid);
    }
}
