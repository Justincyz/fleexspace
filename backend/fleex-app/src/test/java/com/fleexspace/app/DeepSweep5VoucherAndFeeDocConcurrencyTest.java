package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖五轮·后端：① 充值凭证文件体上传端点（同公告附件口径：流式 ≤10MB /
 * 文件头校验 / ClamAV fail-closed / 下载代理；OMS 本客户上传+下载、他客户
 * 404 不泄露、OMP 审核面下载、伪装文件拒收）；② 费用单生成并发双单回滚腿
 * （迁移 37 来源唯一索引：两事务并发同源生成恰一成一败、库内恰一单）。
 */
@AutoConfigureMockMvc
class DeepSweep5VoucherAndFeeDocConcurrencyTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final byte[] PDF = "%PDF-1.7\n%voucher-test\n".getBytes(StandardCharsets.UTF_8);

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired RechargeService rechargeService;
    @Autowired FeeDocumentRepository feeDocumentRepository;
    @Autowired PlatformTransactionManager txManager;

    private Customer newCustomer(long tid, int n, String tag) {
        String account = "d5" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "深挖五客户" + tag + n, tag + " Co.", "US", account, "Init#9kQ2xYz",
                account + "@example.com", "13800005555", true, Set.of(),
                account + "@example.com", "13800005555"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        return c;
    }

    @Test
    void rechargeVoucher_uploadListDownload_crossCustomer404() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D5-" + n, "深挖五租户" + n, "5PAE").getId();
        Customer a = newCustomer(tid, n, "A");
        newCustomer(tid, n, "B");
        String accountA = "d5A" + n;
        String accountB = "d5B" + n;
        RechargeOrder order = rechargeService.submit(tid, a.getId(), "USD",
                new BigDecimal("100.0000"), "SN-D5-" + n, null, accountA, null);

        // 本客户上传凭证（PDF 文件头校验通过、READY）
        String resp = mockMvc.perform(multipart(
                        "/api/oms/billing/recharges/" + order.getId() + "/voucher")
                        .file(new MockMultipartFile("file", "bank-slip.pdf",
                                "application/octet-stream", PDF))
                        .param("account", accountA)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andExpect(jsonPath("$.data.fileName").value("bank-slip.pdf"))
                .andExpect(jsonPath("$.data.downloadable").value(true))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode data = MAPPER.readTree(resp).path("data");
        long attId = data.path("id").asLong();

        // 伪装文件（.pdf 名、非 PDF 头）拒收
        mockMvc.perform(multipart("/api/oms/billing/recharges/" + order.getId() + "/voucher")
                        .file(new MockMultipartFile("file", "fake.pdf",
                                "application/octet-stream",
                                "not a pdf".getBytes(StandardCharsets.UTF_8)))
                        .param("account", accountA)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isBadRequest());

        // 他客户上传/下载一律 404 不泄露存在性
        mockMvc.perform(multipart("/api/oms/billing/recharges/" + order.getId() + "/voucher")
                        .file(new MockMultipartFile("file", "bank-slip.pdf",
                                "application/octet-stream", PDF))
                        .param("account", accountB)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/oms/billing/recharges/" + order.getId()
                        + "/voucher/" + attId + "/download")
                        .param("account", accountB)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound());

        // 本客户下载字节一致；OMP 审核面下载字节一致
        byte[] omsBytes = mockMvc.perform(get("/api/oms/billing/recharges/" + order.getId()
                        + "/voucher/" + attId + "/download")
                        .param("account", accountA)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(PDF, omsBytes);
        byte[] ompBytes = mockMvc.perform(get("/api/omp/recharges/" + order.getId()
                        + "/voucher/" + attId + "/download")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(PDF, ompBytes);

        // OMP 清单呈现一份
        mockMvc.perform(get("/api/omp/recharges/" + order.getId() + "/voucher")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void feeDocumentConcurrentSameSource_exactlyOneSurvives() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D5F-" + n, "深挖五费用租户" + n, "5PAE").getId();
        TransactionTemplate tx = new TransactionTemplate(txManager);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger failure = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        for (int i = 1; i <= 2; i++) {
            String docNo = "D5-FEE-" + i + "-" + n;
            pool.submit(() -> {
                ready.countDown();
                try {
                    go.await(10, TimeUnit.SECONDS);
                    tx.executeWithoutResult(status ->
                            feeDocumentRepository.saveAndFlush(feeDoc(tid, docNo)));
                    success.incrementAndGet();
                } catch (Exception e) {
                    failure.incrementAndGet();
                }
            });
        }
        ready.await(10, TimeUnit.SECONDS);
        go.countDown();
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.SECONDS);
        assertEquals(1, success.get(), "并发同源生成恰一成功");
        assertEquals(1, failure.get(), "并发同源生成恰一回滚");
        long count = feeDocumentRepository.findAll().stream()
                .filter(d -> d.getTenantId().equals(tid)).count();
        assertEquals(1, count, "库内恰一单，不双扣");
    }

    private FeeDocument feeDoc(long tid, String docNo) {
        FeeDocument doc = new FeeDocument();
        doc.setTenantId(tid);
        doc.setDocNo(docNo);
        doc.setSourceType(FeeDocument.SourceType.RENT);
        doc.setSourceId(42L);
        doc.setSourceRef("1@2026-12-20#GOOD");
        doc.setCustomerId(42L);
        doc.setWarehouseId(1L);
        doc.setTotalAmount(new BigDecimal("1.0000"));
        doc.setStatus(FeeDocument.Status.BILLED);
        return doc;
    }
}
