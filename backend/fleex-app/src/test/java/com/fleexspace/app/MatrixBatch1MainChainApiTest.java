// 文件说明：三端接口测试矩阵 §3 缺口第一批黑盒测试（订单/库存/费用主链）。
// 用途：补 OMS 出库/入库动作、OMP 入库审核与费用账单、WMS 客户/盘点/移库等
// 静态盘点未引用接口的 REST 级覆盖；造景最小化（租户/仓/客户/产品），
// 被测接口与断言全部只经公开 API（MockMvc），不存在单据须明示拒绝不 500。
// 来源：2026-12-30 Justin 指示全量测试+三端接口测试；关联 开发文档/三端接口测试矩阵-20261230.md。
// 本批实测接口：OMS inbound-orders/status、inbound-orders/submit、inbound-orders/cancel；
// OMP inbound-orders/status、inbound-orders/approve、inbound-orders/reject、
// inbound-orders/cancel、inbound-orders/complete-cancel；OMS outbound-orders/submit、
// outbound-orders/confirm-truncation、outbound-orders/cancel、outbound-orders/request-interception、
// outbound-orders/change-zip、outbound-orders/change-channel；WMS customers（列表）、
// inventory/stocktakes、stocktakes/submit、stocktakes/cancel、transfers/complete、transfers/cancel；
// OMP bills/documents、bills/generic-fee-records、bills/audit、bills/discard、
// fee-documents/adjustments、fee-documents/recalculate、generic-fee-records/void。
package com.fleexspace.app;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class MatrixBatch1MainChainApiTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long MISSING = 999_999_999L;

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired CustomerService customerService;
    @Autowired ProductRepository productRepository;
    @Autowired OutboundOrderRepository outboundOrderRepository;

    private record Fx(long tenantId, long warehouseId, Customer customer, Product sku) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-MX1-" + n, "矩阵一批租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("MX1WH" + n);
        w.setName("矩阵仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        String account = "mx1cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "矩阵客户" + n, "Mx Co.", "US", account, "Mx!23456789",
                account + "@example.com", "18900000041", true,
                Set.of(w.getId()), account + "@example.com", "18900000041"), "mx1-op");
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, "mx1-op");
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customer.getId());
        p.setSku("MX1-SKU-" + n);
        p.setName("矩阵产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p = productRepository.save(p);
        return new Fx(tid, w.getId(), customer, p);
    }

    private ResultActions call(Fx fx, MockHttpServletRequestBuilder b) throws Exception {
        return mockMvc.perform(b.header("X-Tenant-Id", fx.tenantId()));
    }

    private long idOf(ResultActions actions) throws Exception {
        String body = actions.andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(body).path("data").path("id").asLong();
    }

    /** 不存在单据：明示拒绝（4xx + 业务码非 0），绝不 500/静默成功。 */
    private void assertExplicitReject(Fx fx, MockHttpServletRequestBuilder b) throws Exception {
        var result = call(fx, b).andReturn();
        int code = result.getResponse().getStatus();
        assertTrue(code >= 400 && code < 500, "expected 4xx, got " + code);
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertNotEquals("0", MAPPER.readTree(body).path("code").asText(), body);
    }

    private long createInbound(Fx fx, String tracking) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"arrivalType":"CARTON","trackingNo":"%s",
                 "lines":[{"productId":%d,"forecastQty":5}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), tracking, fx.sku().getId());
        return idOf(call(fx, post("/api/oms/inbound-orders")
                .param("account", fx.customer().getAdminAccount())
                .contentType(MediaType.APPLICATION_JSON).content(body)));
    }

    private long createOutbound(Fx fx) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"USPS","channelType":"WAREHOUSE_LABEL",
                 "recipientName":"Tom","recipientCountry":"US","recipientState":"CA","recipientCity":"Los Angeles",
                 "recipientAddress":"1 Main St","recipientZip":"90001","currency":"USD",
                 "lines":[{"productId":%d,"qty":1}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), fx.sku().getId());
        return idOf(call(fx, post("/api/oms/outbound-orders")
                .param("account", fx.customer().getAdminAccount())
                .contentType(MediaType.APPLICATION_JSON).content(body)));
    }

    // ---------- OMS 入库主链：status / submit / cancel ----------
    @Test
    void omsInbound_statusSubmitCancel_viaRest() throws Exception {
        Fx fx = scenario();
        long id = createInbound(fx, "MX1-IN-1");
        String acct = fx.customer().getAdminAccount();
        call(fx, get("/api/oms/inbound-orders/" + id + "/status").param("account", acct))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("DRAFT"));
        call(fx, post("/api/oms/inbound-orders/" + id + "/submit").param("account", acct))
                .andExpect(status().isOk());
        call(fx, get("/api/oms/inbound-orders/" + id + "/status").param("account", acct))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.not("DRAFT")));

        long id2 = createInbound(fx, "MX1-IN-2");
        call(fx, post("/api/oms/inbound-orders/" + id2 + "/cancel").param("account", acct))
                .andExpect(status().isOk());
        call(fx, get("/api/oms/inbound-orders/" + id2 + "/status").param("account", acct))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("CANCELLING"));
        call(fx, post("/api/omp/inbound-orders/" + id2 + "/complete-cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));
    }

    // ---------- OMP 入库审核主链：status / approve / reject / cancel / complete-cancel ----------
    @Test
    void ompInbound_statusApproveRejectCancelCompleteCancel_viaRest() throws Exception {
        Fx fx = scenario();
        String acct = fx.customer().getAdminAccount();

        long approveId = createInbound(fx, "MX1-OMP-A");
        call(fx, post("/api/oms/inbound-orders/" + approveId + "/submit").param("account", acct))
                .andExpect(status().isOk());
        call(fx, get("/api/omp/inbound-orders/" + approveId + "/status"))
                .andExpect(status().isOk());
        call(fx, post("/api/omp/inbound-orders/" + approveId + "/approve"))
                .andExpect(status().isOk());

        long rejectId = createInbound(fx, "MX1-OMP-R");
        call(fx, post("/api/oms/inbound-orders/" + rejectId + "/submit").param("account", acct))
                .andExpect(status().isOk());
        call(fx, post("/api/omp/inbound-orders/" + rejectId + "/reject"))
                .andExpect(status().isOk());
        call(fx, get("/api/omp/inbound-orders/" + rejectId + "/status"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("REJECTED"));

        long cancelId = createInbound(fx, "MX1-OMP-C");
        call(fx, post("/api/oms/inbound-orders/" + cancelId + "/submit").param("account", acct))
                .andExpect(status().isOk());
        call(fx, post("/api/omp/inbound-orders/" + cancelId + "/approve")).andExpect(status().isOk());
        var cancelResult = call(fx, post("/api/omp/inbound-orders/" + cancelId + "/cancel")).andReturn();
        int cancelCode = cancelResult.getResponse().getStatus();
        if (cancelCode == 200) {
            String st = MAPPER.readTree(cancelResult.getResponse()
                    .getContentAsString(StandardCharsets.UTF_8)).path("data").path("status").asText();
            if ("CANCELLING".equals(st)) {
                call(fx, post("/api/omp/inbound-orders/" + cancelId + "/complete-cancel"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.status").value("CANCELLED"));
            }
        } else {
            // 已审核单不可直接取消时须明示拒绝，且 complete-cancel 非 CANCELLING 回 409 类拒绝
            assertTrue(cancelCode >= 400 && cancelCode < 500);
            assertExplicitReject(fx, post("/api/omp/inbound-orders/" + cancelId + "/complete-cancel"));
        }
    }

    // ---------- OMS 出库主链：change-zip / change-channel / cancel + submit 等明示面 ----------
    @Test
    void omsOutbound_changeZipChannelCancel_andSubmitFaces_viaRest() throws Exception {
        Fx fx = scenario();
        String acct = fx.customer().getAdminAccount();
        long id = createOutbound(fx);
        // 改址/改渠道仅异常单可做（TC-WP05-011）：造景直写异常状态位，断言走 REST
        OutboundOrder seeded = outboundOrderRepository.findById(id).orElseThrow();
        seeded.setOmsStatus(OutboundOrder.OmsStatus.ABNORMAL);
        outboundOrderRepository.save(seeded);
        call(fx, post("/api/oms/outbound-orders/" + id + "/change-zip")
                .param("account", acct).param("newZip", "90210"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recipientZip").value("90210"));
        call(fx, post("/api/oms/outbound-orders/" + id + "/change-channel")
                .param("account", acct).param("channelCode", "UPS")
                .param("channelType", "WAREHOUSE_LABEL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.channelCode").value("UPS"));

        // 草稿态 confirm-truncation / request-interception 须明示拒绝不静默
        assertExplicitReject(fx, post("/api/oms/outbound-orders/" + id + "/confirm-truncation")
                .param("account", acct));
        assertExplicitReject(fx, post("/api/oms/outbound-orders/" + id + "/request-interception")
                .param("account", acct));

        // submit：无库存/余额场景要么成功要么明示业务拒绝，绝不 500
        var submit = call(fx, post("/api/oms/outbound-orders/" + id + "/submit")
                .param("account", acct)).andReturn();
        assertTrue(submit.getResponse().getStatus() < 500,
                "submit must not 500: " + submit.getResponse().getContentAsString(StandardCharsets.UTF_8));

        long id2 = createOutbound(fx);
        call(fx, post("/api/oms/outbound-orders/" + id2 + "/cancel").param("account", acct))
                .andExpect(status().isOk());
    }

    // ---------- WMS 客户 / 盘点主链 ----------
    @Test
    void wmsCustomers_andStocktakeCancel_viaRest() throws Exception {
        Fx fx = scenario();
        call(fx, get("/api/wms/customers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id==" + fx.customer().getId() + ")]").exists());

        String body = """
                {"customerId":%d,"warehouseId":%d,"scopeType":"WAREHOUSE"}
                """.formatted(fx.customer().getId(), fx.warehouseId());
        var created = call(fx, post("/api/wms/inventory/stocktakes")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        if (created.getResponse().getStatus() == 200) {
            long stocktakeId = MAPPER.readTree(created.getResponse()
                    .getContentAsString(StandardCharsets.UTF_8)).path("data").path("id").asLong();
            call(fx, post("/api/wms/inventory/stocktakes/" + stocktakeId + "/cancel"))
                    .andExpect(status().isOk());
        } else {
            // scopeType 枚举不符等须明示拒绝；cancel 不存在盘点同样明示
            assertTrue(created.getResponse().getStatus() < 500);
            assertExplicitReject(fx, post("/api/wms/inventory/stocktakes/" + MISSING + "/cancel"));
        }
        assertExplicitReject(fx, post("/api/wms/inventory/stocktakes/" + MISSING + "/submit")
                .contentType(MediaType.APPLICATION_JSON).content("{}"));
    }

    // ---------- 费用/账单/移库：不存在单据明示拒绝面 ----------
    @Test
    void feeBillTransfer_missingDocs_explicitReject_viaRest() throws Exception {
        Fx fx = scenario();
        assertExplicitReject(fx, get("/api/omp/bills/" + MISSING + "/documents"));
        assertExplicitReject(fx, get("/api/omp/bills/" + MISSING + "/generic-fee-records"));
        assertExplicitReject(fx, post("/api/omp/bills/" + MISSING + "/audit"));
        assertExplicitReject(fx, post("/api/omp/bills/" + MISSING + "/discard"));
        assertExplicitReject(fx, post("/api/omp/fee-documents/" + MISSING + "/adjustments")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"矩阵调整\",\"amount\":1.00}"));
        assertExplicitReject(fx, post("/api/omp/generic-fee-records/" + MISSING + "/void"));
        assertExplicitReject(fx, post("/api/wms/inventory/transfers/" + MISSING + "/complete"));
        assertExplicitReject(fx, post("/api/wms/inventory/transfers/" + MISSING + "/cancel"));
        // recalculate 走异步任务：不存在单据须任务失败明示或 4xx，绝不静默成功
        var recalc = call(fx, post("/api/omp/fee-documents/" + MISSING + "/recalculate")).andReturn();
        assertTrue(recalc.getResponse().getStatus() < 500);
        if (recalc.getResponse().getStatus() == 200) {
            String body = recalc.getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertTrue(body.contains("FAIL") || body.contains("failureReason"),
                    "recalculate missing doc must surface failure: " + body);
        }
    }
}
