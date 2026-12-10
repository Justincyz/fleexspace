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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 换标作业记录 REST 面（契约 WMS v1.0.20 / OMS v1.0.21，TC-WP07-013 落点）：
 * WMS 换标服务队列 + 作业推进（建单 → 开始 → 拣货 → 完成录实际件数）；
 * OMS 只读可见面客户定界（账号定归属、他人记录 404、写方法 405）。
 * 造景走服务层，断言只走 REST。
 */
@AutoConfigureMockMvc
class RelabelWorkEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "rlb-op";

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

    private record Fx(long tenantId, Warehouse warehouse, Customer custA, Customer custB,
                      String accountA, String accountB, Product prodA, ReturnOrder order, Long lineId) {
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
        String account = "rlb" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "换标面客户" + tag + n, tag + " Co.", "US", account, "Rlb!23456789",
                account + "@example.com", "18900000043", true,
                usableWarehouseIds, account + "@example.com", "18900000043"), OP);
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

    /** 客户 A 一张已清点退件单（6 件正品），供 WMS 建换标作业。 */
    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-RLB-" + n, "换标面租户" + n, "5PAE").getId();
        Warehouse w = newWarehouse(tid, "RLBWH-" + n);
        Customer custA = newCustomer(tid, n, "A", Set.of(w.getId()));
        Customer custB = newCustomer(tid, n, "B", Set.of(w.getId()));
        Product prodA = newProduct(tid, custA.getId(), "RLB-A1-" + n);
        ReturnOrder order = returnService.createReturn(tid, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.PLATFORM, custA.getId(), w.getId(), "RLB-TRK-" + n, "RM-RLB-" + n, true,
                List.of(new ReturnService.LineSpec(prodA.getId(), 6))), OP);
        returnService.registerArrival(tid, order.getId(), OP);
        Long lineId = returnService.listLines(tid, order.getId()).get(0).getId();
        returnService.count(tid, order.getId(), lineId, 6, 0, OP);
        returnService.closeCounting(tid, order.getId(), true, OP);
        return new Fx(tid, w, custA, custB, "rlbA" + n, "rlbB" + n, prodA, order, lineId);
    }

    private String createBody(Fx fx, int plannedQty) {
        return "{\"returnOrderId\":" + fx.order().getId() + ",\"returnLineId\":" + fx.lineId()
                + ",\"plannedQty\":" + plannedQty + ",\"newFnsku\":\"B0-NEW\",\"newFnskuBarcode\":\"B0-NEW-BC\"}";
    }

    @Test
    void wmsLifecycle_queueFiltersAndStateMachine() throws Exception {
        Fx fx = scenario();

        // 建单 → PENDING + FRST 任务号
        String created = mockMvc.perform(post("/api/wms/relabel-work-records")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(createBody(fx, 6)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.docNo").value(org.hamcrest.Matchers.startsWith("FRST")))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.plannedQty").value(6))
                .andReturn().getResponse().getContentAsString();
        long recordId = ((Number) com.jayway.jsonpath.JsonPath.read(created, "$.data.id")).longValue();

        // 同行第二张未完成作业 → 409/400 拦截（服务层 ILLEGAL_STATE_TRANSITION）
        mockMvc.perform(post("/api/wms/relabel-work-records")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(createBody(fx, 1)))
                .andExpect(status().is4xxClientError());

        // 队列：按状态页签筛选
        mockMvc.perform(get("/api/wms/relabel-work-records").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouse().getId()))
                        .param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));
        mockMvc.perform(get("/api/wms/relabel-work-records").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouse().getId()))
                        .param("status", "COMPLETED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        // 跳步完成被拒（尚未开始处理）
        mockMvc.perform(post("/api/wms/relabel-work-records/" + recordId + "/complete")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"completedQty\":4}"))
                .andExpect(status().is4xxClientError());

        // 开始 → 待拣货；拣货 → 处理中；完成（实际 4 件）
        mockMvc.perform(post("/api/wms/relabel-work-records/" + recordId + "/start")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("TO_PICK"));
        mockMvc.perform(post("/api/wms/relabel-work-records/" + recordId + "/pick")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PROCESSING"));
        mockMvc.perform(post("/api/wms/relabel-work-records/" + recordId + "/complete")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"completedQty\":4}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.completedQty").value(4));

        // 按退件单回查
        mockMvc.perform(get("/api/wms/relabel-work-records/by-return-order/" + fx.order().getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].returnOrderId").value(fx.order().getId()));
    }

    /**
     * 队列仓库隔离钉（换标队列仓库切换面补齐包）：同租户两仓各建一张作业，
     * 队列按 warehouseId 严格分仓——全量与各状态页签均互不可见；他租户的
     * warehouseId 回空集不泄露（服务层按 tenantId + warehouseId 定界查询，
     * 与盘点列表 §59 仓库维度同形；停用仓不挡列表回读——停用只挡新建单据，
     * 既有作业仍须可查可清，沿 WAREHOUSE_DISABLED 守卫既有口径）。
     */
    @Test
    void wmsQueue_warehouseIsolation() throws Exception {
        Fx fx = scenario();
        long tid = fx.tenantId();
        int n = SEQ.incrementAndGet();

        // 第二仓 + 同客户一张已清点退件单（4 件正品）
        Warehouse whB = newWarehouse(tid, "RLBWH-B" + n);
        ReturnOrder orderB = returnService.createReturn(tid, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.PLATFORM, fx.custA().getId(), whB.getId(), "RLB-TRK-B" + n,
                "RM-RLB-B" + n, true,
                List.of(new ReturnService.LineSpec(fx.prodA().getId(), 4))), OP);
        returnService.registerArrival(tid, orderB.getId(), OP);
        Long lineIdB = returnService.listLines(tid, orderB.getId()).get(0).getId();
        returnService.count(tid, orderB.getId(), lineIdB, 4, 0, OP);
        returnService.closeCounting(tid, orderB.getId(), true, OP);

        // A 仓作业保持 PENDING；B 仓作业推进到 PROCESSING
        mockMvc.perform(post("/api/wms/relabel-work-records")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(createBody(fx, 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warehouseId").value(fx.warehouse().getId()));
        String createdB = mockMvc.perform(post("/api/wms/relabel-work-records")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"returnOrderId\":" + orderB.getId() + ",\"returnLineId\":" + lineIdB
                                + ",\"plannedQty\":3}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warehouseId").value(whB.getId()))
                .andReturn().getResponse().getContentAsString();
        long recordIdB = ((Number) com.jayway.jsonpath.JsonPath.read(createdB, "$.data.id")).longValue();
        mockMvc.perform(post("/api/wms/relabel-work-records/" + recordIdB + "/start")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/wms/relabel-work-records/" + recordIdB + "/pick")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PROCESSING"));

        long whA = fx.warehouse().getId();
        // 全量：各仓只见本仓
        mockMvc.perform(get("/api/wms/relabel-work-records").header("X-Tenant-Id", tid)
                        .param("warehouseId", String.valueOf(whA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].warehouseId").value(whA));
        mockMvc.perform(get("/api/wms/relabel-work-records").header("X-Tenant-Id", tid)
                        .param("warehouseId", String.valueOf(whB.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].id").value(recordIdB));
        // 状态页签随仓：PENDING 只在 A、PROCESSING 只在 B
        mockMvc.perform(get("/api/wms/relabel-work-records").header("X-Tenant-Id", tid)
                        .param("warehouseId", String.valueOf(whA)).param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));
        mockMvc.perform(get("/api/wms/relabel-work-records").header("X-Tenant-Id", tid)
                        .param("warehouseId", String.valueOf(whB.getId())).param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
        mockMvc.perform(get("/api/wms/relabel-work-records").header("X-Tenant-Id", tid)
                        .param("warehouseId", String.valueOf(whA)).param("status", "PROCESSING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
        mockMvc.perform(get("/api/wms/relabel-work-records").header("X-Tenant-Id", tid)
                        .param("warehouseId", String.valueOf(whB.getId())).param("status", "PROCESSING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));
        // 他租户以本租户 warehouseId 查询 → 空集（租户定界，不泄露存在性）
        long otherTid = tenantService.createTenant("T-RLB-X" + n, "换标面他租户" + n, "5PAE").getId();
        mockMvc.perform(get("/api/wms/relabel-work-records").header("X-Tenant-Id", otherTid)
                        .param("warehouseId", String.valueOf(whA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void omsReadFace_customerScopeAndReadOnly() throws Exception {
        Fx fx = scenario();
        String created = mockMvc.perform(post("/api/wms/relabel-work-records")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(createBody(fx, 6)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long recordId = ((Number) com.jayway.jsonpath.JsonPath.read(created, "$.data.id")).longValue();

        // 本客户可见、他客户不可见
        mockMvc.perform(get("/api/oms/relabel-work-records").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].docNo").value(org.hamcrest.Matchers.startsWith("FRST")));
        mockMvc.perform(get("/api/oms/relabel-work-records").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountB()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        // 详情定界：他人 404 不泄露
        mockMvc.perform(get("/api/oms/relabel-work-records/" + recordId)
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/oms/relabel-work-records/" + recordId)
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountB()))
                .andExpect(status().isNotFound());

        // OMS 面只读：写方法 405
        mockMvc.perform(post("/api/oms/relabel-work-records").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA())
                        .contentType(MediaType.APPLICATION_JSON).content(createBody(fx, 1)))
                .andExpect(status().isMethodNotAllowed());
    }
}
