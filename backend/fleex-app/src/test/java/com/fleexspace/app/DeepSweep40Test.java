package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖四十轮：① 充值凭证 summary 与公告/工单附件同形补齐（OMS 本客户/
 * OMP 审核面 count/总字节/上限 5/剩余，他客户与他租户 404）；② 附件容量
 * 水位 status 补 breakdownBytes 分项（announcement/voucher/ticket，
 * 分项和=usedBytes，运营不再只能从巡检审计字符串看分项）。TDD 先红后绿。
 */
@AutoConfigureMockMvc
class DeepSweep40Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final byte[] PDF = "%PDF-1.7\n%deep40\n".getBytes(StandardCharsets.UTF_8);
    private final ObjectMapper json = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired RechargeService rechargeService;

    private Customer newCustomer(long tid, int n, String tag) {
        String account = "d40" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "深挖四十客户" + tag + n, tag + " Co.", "US", account, "Init#9kQ2xYz",
                account + "@example.com", "13800005555", true, Set.of(),
                account + "@example.com", "13800005555"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        return c;
    }

    @Test
    void voucherSummary_omsAndOmpScoped() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D40-" + n, "深挖四十租户" + n, "5PAE").getId();
        Customer a = newCustomer(tid, n, "A");
        newCustomer(tid, n, "B");
        RechargeOrder order = rechargeService.submit(tid, a.getId(), "USD",
                new BigDecimal("100.0000"), "SN-D40-" + n, null, "d40A" + n, null);
        mockMvc.perform(multipart("/api/oms/billing/recharges/" + order.getId() + "/voucher")
                        .file(new MockMultipartFile("file", "slip.pdf",
                                "application/octet-stream", PDF))
                        .param("account", "d40A" + n)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk());

        JsonNode oms = getJson("/api/oms/billing/recharges/" + order.getId() + "/voucher/summary",
                tid, "d40A" + n);
        assertEquals(1, oms.path("count").asLong());
        assertEquals(PDF.length, oms.path("totalSizeBytes").asLong());
        assertEquals(5, oms.path("maxCount").asInt());
        assertEquals(10L * 1024 * 1024, oms.path("maxFileSizeBytes").asLong());
        assertEquals(4, oms.path("remainingCount").asInt());

        JsonNode omp = getJson("/api/omp/recharges/" + order.getId() + "/voucher/summary", tid, null);
        assertEquals(1, omp.path("count").asLong());
        assertEquals(4, omp.path("remainingCount").asInt());

        // 他客户 / 他租户统一 404 不泄露存在性
        mockMvc.perform(get("/api/oms/billing/recharges/" + order.getId() + "/voucher/summary")
                        .param("account", "d40B" + n).header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/omp/recharges/" + order.getId() + "/voucher/summary")
                        .header("X-Tenant-Id", tid + 999))
                .andExpect(status().isNotFound());
    }

    @Test
    void capacityStatus_breakdownBytesSumsToUsed() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D40C-" + n, "深挖四十容量租户" + n, "5PAE").getId();
        Customer a = newCustomer(tid, n, "C");
        RechargeOrder order = rechargeService.submit(tid, a.getId(), "USD",
                new BigDecimal("50.0000"), "SN-D40C-" + n, null, "d40C" + n, null);
        mockMvc.perform(multipart("/api/oms/billing/recharges/" + order.getId() + "/voucher")
                        .file(new MockMultipartFile("file", "slip.pdf",
                                "application/octet-stream", PDF))
                        .param("account", "d40C" + n)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk());

        JsonNode status = getJson("/api/omp/announcements/attachment-capacity", tid, null);
        JsonNode breakdown = status.path("breakdownBytes");
        assertTrue(breakdown.isObject(), "status 必须带 breakdownBytes 分项");
        assertEquals(PDF.length, breakdown.path("voucher").asLong());
        assertEquals(0, breakdown.path("announcement").asLong());
        long sum = 0;
        var fields = breakdown.fields();
        while (fields.hasNext()) {
            sum += fields.next().getValue().asLong();
        }
        assertEquals(status.path("usedBytes").asLong(), sum, "分项和必须等于 usedBytes");
    }

    private JsonNode getJson(String url, long tid, String account) throws Exception {
        var req = get(url).header("X-Tenant-Id", tid);
        if (account != null) {
            req = req.param("account", account);
        }
        String resp = mockMvc.perform(req).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(resp).path("data");
    }
}
