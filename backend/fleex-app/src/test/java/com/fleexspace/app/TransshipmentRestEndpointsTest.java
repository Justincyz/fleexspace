package com.fleexspace.app;

import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 转运单 REST 端点补齐包·REST 级（QA 自动化 B2 登记的端点缺口销项）：
 * TransshipmentService（WP-05 服务层）此前无任何 REST 暴露，TC-WP05-012/013/014 REST 不可达。
 * 本类覆盖：OMS 建单全链 + 账号→客户范围（跨客户 403 / 未知账号 404）、FBA 附件守卫前移、
 * WMS 仓库维度列表/详情（跨仓 404）、逐箱收货（部分收/收齐/0 箱拒绝）、
 * ★TC-WP05-013 未收齐关单守卫（409 + 原文文案 + SHIP_BLOCKED 留痕 + 未收箱入口保留）、
 * TC-WP05-014 部分转运（按行出库 PARTIALLY_SHIPPED → SHIPPED、全程零费用单）、
 * TC-WP05-012 计费留痕经详情下发（feeTraceNote 基数；金额构成受黄金数据集批准门，本类不断金额）。
 */
@AutoConfigureMockMvc
class TransshipmentRestEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "transfer-op";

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
    FeeDocumentRepository feeDocumentRepository;

    private record Fx(long tenantId, long warehouseId, long otherWarehouseId, Customer customer,
                      Customer otherCustomer, Product sku, Product sku2) {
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

    private Customer newCustomer(long tid, String account, Set<Long> warehouseIds) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "转运客户-" + account, "Transfer Co.", "US", account, "Trans!234567",
                account + "@example.com", "18900000022", true,
                warehouseIds, account + "@example.com", "18900000022"), OP);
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
        p.setNewPending(false);
        return productRepository.save(p);
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-TRANS-" + n, "转运租户" + n, "5PAE").getId();
        Warehouse w = newWarehouse(tid, "TRWH" + n);
        Warehouse w2 = newWarehouse(tid, "TRWHX" + n);
        Customer customer = newCustomer(tid, "transcust" + n, Set.of(w.getId()));
        Customer other = newCustomer(tid, "transcustx" + n, Set.of(w.getId()));
        Product sku = newProduct(tid, customer.getId(), "TRANS-SKU-" + n);
        Product sku2 = newProduct(tid, customer.getId(), "TRANS-SKU2-" + n);
        return new Fx(tid, w.getId(), w2.getId(), customer, other, sku, sku2);
    }

    /** OMS 建单（REST）：一行两箱（1.814 / 27.216 kg，TC-WP05-012/013 的 kg 基数），回单据 id。 */
    private long createViaRest(Fx fx, String destinationType, int attachmentCount) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"destinationType":"%s","attachmentCount":%d,
                 "lines":[{"productId":%d,"boxWeightsKg":[1.814,27.216]}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), destinationType, attachmentCount,
                fx.sku().getId());
        String resp = mockMvc.perform(post("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.status").value("PENDING_RECEIPT"))
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(resp, "$.data.id")).longValue();
    }

    private String omsDetail(Fx fx, long orderId) throws Exception {
        return mockMvc.perform(get("/api/oms/transshipment-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private String wmsDetail(Fx fx, long orderId) throws Exception {
        return mockMvc.perform(get("/api/wms/transshipment-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private long firstLineId(String detailJson) {
        return ((Number) JsonPath.read(detailJson, "$.data.lines[0].line.id")).longValue();
    }

    private void receive(Fx fx, long orderId, long lineId, int boxCount) throws Exception {
        mockMvc.perform(post("/api/wms/transshipment-orders/" + orderId + "/lines/" + lineId + "/receive-boxes")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"boxCount\":" + boxCount + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));
    }

    // ---------------------------------------------------------- OMS 建单与范围

    @Test
    void omsCreate_detailShowsLinesBoxesAndTraces() throws Exception {
        Fx fx = scenario();
        long orderId = createViaRest(fx, "OTHER", 0);

        String detail = omsDetail(fx, orderId);
        assertEquals("PENDING_RECEIPT", JsonPath.read(detail, "$.data.order.status"));
        assertEquals(1, (int) JsonPath.read(detail, "$.data.lines.length()"));
        assertEquals(2, (int) JsonPath.read(detail, "$.data.lines[0].boxes.length()"));
        assertEquals(fx.sku().getSku(), JsonPath.read(detail, "$.data.lines[0].line.sku"));
        assertEquals(2, (int) JsonPath.read(detail, "$.data.lines[0].line.boxCount"));
        assertEquals("CREATE", JsonPath.read(detail, "$.data.traces[0].action"));
    }

    @Test
    void omsCreate_fbaWithoutAttachment_rejected400() throws Exception {
        Fx fx = scenario();
        String body = """
                {"customerId":%d,"warehouseId":%d,"destinationType":"FBA","attachmentCount":0,
                 "lines":[{"productId":%d,"boxWeightsKg":[2]}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), fx.sku().getId());
        mockMvc.perform(post("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("附件")));
    }

    // ---------------------------------------------------------- D-22-01 @Valid 收口回归

    @Test
    void omsCreate_missingWarehouseId_returns400Envelope_not500() throws Exception {
        Fx fx = scenario();
        // D-22-01 登记实例（QA 第 22 轮 T2）：省略 warehouseId 修复前回 500 + 原生错误体，
        // 补 @Valid 后须回 400 信封明示（VALIDATION_FAILED + 字段名），不得穿透服务层。
        String body = """
                {"customerId":%d,"destinationType":"OTHER","attachmentCount":0,
                 "lines":[{"productId":%d,"boxWeightsKg":[2]}]}
                """.formatted(fx.customer().getId(), fx.sku().getId());
        mockMvc.perform(post("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("warehouseId")));
    }

    @Test
    void omsCreate_missingLines_returns400Envelope() throws Exception {
        Fx fx = scenario();
        // lines 补 @NotNull（与出库 CreateOutboundRequest.lines 同口径）：省略 lines 回 400 信封明示。
        String body = """
                {"customerId":%d,"warehouseId":%d,"destinationType":"OTHER","attachmentCount":0}
                """.formatted(fx.customer().getId(), fx.warehouseId());
        mockMvc.perform(post("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("明细行不能为空")));
    }

    @Test
    void omsCreate_lineMissingProductId_returns400Envelope_cascade() throws Exception {
        Fx fx = scenario();
        // lines 补 @Valid 级联：行内省略 productId 由 DTO 注解在 REST 层拦截回 400 信封，
        // 不再穿透到服务层回 404「产品不存在: null」（QA 第 22 轮登记形态）。
        String body = """
                {"customerId":%d,"warehouseId":%d,"destinationType":"OTHER","attachmentCount":0,
                 "lines":[{"boxWeightsKg":[2]}]}
                """.formatted(fx.customer().getId(), fx.warehouseId());
        mockMvc.perform(post("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message", containsString("productId")));
    }

    @Test
    void omsCreate_crossCustomer403_unknownAccount404() throws Exception {
        Fx fx = scenario();
        // 以本人账号为他人客户建单 → 403 FORBIDDEN
        String body = """
                {"customerId":%d,"warehouseId":%d,"destinationType":"OTHER","attachmentCount":0,
                 "lines":[{"productId":%d,"boxWeightsKg":[2]}]}
                """.formatted(fx.otherCustomer().getId(), fx.warehouseId(), fx.sku().getId());
        mockMvc.perform(post("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 未知账号 → 404 ACCOUNT_NOT_FOUND
        mockMvc.perform(post("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", "no-such-account")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void omsList_scopedToOwnCustomer_withStatusFilter() throws Exception {
        Fx fx = scenario();
        long orderId = createViaRest(fx, "OTHER", 0);

        mockMvc.perform(get("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(orderId));

        // 他人客户列表为空（范围由账号归属定）
        mockMvc.perform(get("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.otherCustomer().getAdminAccount()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        // 状态筛选：PENDING_RECEIPT 命中、SHIPPED 不命中
        mockMvc.perform(get("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .param("status", "PENDING_RECEIPT"))
                .andExpect(jsonPath("$.data.length()").value(1));
        mockMvc.perform(get("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .param("status", "SHIPPED"))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void omsDetail_crossCustomer403_missing404() throws Exception {
        Fx fx = scenario();
        long orderId = createViaRest(fx, "OTHER", 0);

        mockMvc.perform(get("/api/oms/transshipment-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.otherCustomer().getAdminAccount()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/oms/transshipment-orders/999999999")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ---------------------------------------------------------- WMS 仓库维度与收货

    @Test
    void wmsListAndDetail_warehouseScope_crossWarehouse404() throws Exception {
        Fx fx = scenario();
        long orderId = createViaRest(fx, "OTHER", 0);

        mockMvc.perform(get("/api/wms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(orderId));

        // 他仓台账为空
        mockMvc.perform(get("/api/wms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.otherWarehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        // 跨仓详情 → 404（不泄露他仓单据存在性）
        mockMvc.perform(get("/api/wms/transshipment-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.otherWarehouseId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void wmsReceive_zeroBoxRejected_partialThenFull() throws Exception {
        Fx fx = scenario();
        long orderId = createViaRest(fx, "OTHER", 0);
        long lineId = firstLineId(wmsDetail(fx, orderId));

        // 0 箱收货被拒（TC-WP05-014 约束）
        mockMvc.perform(post("/api/wms/transshipment-orders/" + orderId + "/lines/" + lineId + "/receive-boxes")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"boxCount\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 收 1/2 箱 → 部分收货
        receive(fx, orderId, lineId, 1);
        assertEquals("PARTIALLY_RECEIVED", JsonPath.read(wmsDetail(fx, orderId), "$.data.order.status"));

        // 补收第 2 箱 → 收齐
        receive(fx, orderId, lineId, 1);
        String detail = wmsDetail(fx, orderId);
        assertEquals("RECEIVED", JsonPath.read(detail, "$.data.order.status"));
        assertEquals(2, (int) JsonPath.read(detail, "$.data.lines[0].line.receivedBoxCount"));
    }

    @Test
    void wmsReceive_lineNotInOrder_404() throws Exception {
        Fx fx = scenario();
        long orderId = createViaRest(fx, "OTHER", 0);
        long otherOrderId = createViaRest(fx, "OTHER", 0);
        long foreignLineId = firstLineId(wmsDetail(fx, otherOrderId));

        mockMvc.perform(post("/api/wms/transshipment-orders/" + orderId + "/lines/" + foreignLineId + "/receive-boxes")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"boxCount\":1}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ---------------------------------------------------------- ★TC-WP05-013 未收齐关单守卫

    @Test
    void tc013_shipBlockedWhenNotFullyReceived_blockedTraceRemains_entryKept() throws Exception {
        Fx fx = scenario();
        long orderId = createViaRest(fx, "OTHER", 0);
        long lineId = firstLineId(wmsDetail(fx, orderId));

        // 只收 1/2 箱后出库 → 409，服务层原文文案透出
        receive(fx, orderId, lineId, 1);
        mockMvc.perform(post("/api/wms/transshipment-orders/" + orderId + "/lines/" + lineId + "/ship-line")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"relabelQty\":0}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"))
                .andExpect(jsonPath("$.message", containsString("未收齐禁止出库关单")));

        // 单据保持待收（不关单），拦截留痕 SHIP_BLOCKED 存在
        String detail = wmsDetail(fx, orderId);
        assertEquals("PARTIALLY_RECEIVED", JsonPath.read(detail, "$.data.order.status"));
        java.util.List<String> actions = JsonPath.read(detail, "$.data.traces[*].action");
        org.junit.jupiter.api.Assertions.assertTrue(actions.contains("SHIP_BLOCKED"),
                "拦截留痕 SHIP_BLOCKED 应存在，实际: " + actions);

        // 未收箱收货入口保留：补收 → 收齐 → 出库关单
        receive(fx, orderId, lineId, 1);
        mockMvc.perform(post("/api/wms/transshipment-orders/" + orderId + "/lines/" + lineId + "/ship-line")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"relabelQty\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SHIPPED"));
    }

    // ---------------------------------------------------------- TC-WP05-014 部分转运

    @Test
    void tc014_partialShipment_lineByLine_noFeeDocuments() throws Exception {
        Fx fx = scenario();
        // 两行建单（REST）
        String body = """
                {"customerId":%d,"warehouseId":%d,"destinationType":"OTHER","attachmentCount":0,
                 "lines":[{"productId":%d,"boxWeightsKg":[2]},{"productId":%d,"boxWeightsKg":[3]}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), fx.sku().getId(), fx.sku2().getId());
        String resp = mockMvc.perform(post("/api/oms/transshipment-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long orderId = ((Number) JsonPath.read(resp, "$.data.id")).longValue();

        String detail = wmsDetail(fx, orderId);
        long line1 = ((Number) JsonPath.read(detail, "$.data.lines[0].line.id")).longValue();
        long line2 = ((Number) JsonPath.read(detail, "$.data.lines[1].line.id")).longValue();
        receive(fx, orderId, line1, 1);
        receive(fx, orderId, line2, 1);
        assertEquals("RECEIVED", JsonPath.read(wmsDetail(fx, orderId), "$.data.order.status"));

        // 按行出库：先出一行 → 部分转运
        mockMvc.perform(post("/api/wms/transshipment-orders/" + orderId + "/lines/" + line1 + "/ship-line")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"relabelQty\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PARTIALLY_SHIPPED"));

        // 剩余行出库 → 关单
        mockMvc.perform(post("/api/wms/transshipment-orders/" + orderId + "/lines/" + line2 + "/ship-line")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"relabelQty\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SHIPPED"));

        // 全程零费用单（规格 §5.5），留痕齐全
        assertEquals(0, feeDocumentRepository.count());
        java.util.List<String> actions = JsonPath.read(wmsDetail(fx, orderId), "$.data.traces[*].action");
        org.junit.jupiter.api.Assertions.assertTrue(actions.contains("SHIP_LINE"));
    }

    // ---------------------------------------------------------- TC-WP05-012 计费留痕（结构与基数）

    @Test
    void tc012_feeTraceNote_carriesBoxWeightsAndActualRelabelQty() throws Exception {
        Fx fx = scenario();
        long orderId = createViaRest(fx, "OTHER", 0);
        long lineId = firstLineId(wmsDetail(fx, orderId));
        receive(fx, orderId, lineId, 2);

        mockMvc.perform(post("/api/wms/transshipment-orders/" + orderId + "/lines/" + lineId + "/ship-line")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"relabelQty\":4}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SHIPPED"));

        // 计费留痕经详情下发：逐箱重量基数 + 实际换标件数（金额构成受黄金数据集批准门，本类不断金额）
        mockMvc.perform(get("/api/wms/transshipment-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lines[0].line.status").value("SHIPPED"))
                .andExpect(jsonPath("$.data.lines[0].line.relabelQty").value(4))
                .andExpect(jsonPath("$.data.lines[0].line.feeTraceNote", containsString("1.814")))
                .andExpect(jsonPath("$.data.lines[0].line.feeTraceNote", containsString("27.216")))
                .andExpect(jsonPath("$.data.lines[0].line.feeTraceNote", containsString("实际换标件数=4")))
                .andExpect(jsonPath("$.data.traces[*].action", hasItem("SHIP_LINE")));
        assertEquals(0, feeDocumentRepository.count());
    }
}
