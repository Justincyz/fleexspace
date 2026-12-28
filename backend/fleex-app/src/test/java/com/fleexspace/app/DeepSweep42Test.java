package com.fleexspace.app;

import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.service.BillService;
import com.fleexspace.billing.service.GenericFeeRecordService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.PdaBindToken;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.PdaBindTokenRepository;
import com.fleexspace.masterdata.service.PdaDeviceService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖四十二轮：① 账单导出漏通用费用明细（§149 登记——通用费用随账单
 * 汇集计入总额，导出 xlsx 此前只写费用单行，明细和≠总额对账断裂）；
 * ② PDA bind-token 清理调度面（§161 登记——手动清理面 §161 已备，
 * 调度未接；仿凭证保留期 cleanupConfigured，dry-run 默认开、保留期
 * 可配，调度主开关仍默认关 D0020）。TDD 先红后绿。
 */
class DeepSweep42Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired GenericFeeRecordService genericFeeService;
    @Autowired BillService billService;
    @Autowired PdaDeviceService pdaDeviceService;
    @Autowired PdaBindTokenRepository bindTokenRepository;

    @Test
    void exportBill_includesGenericFeeRows_detailSumMatchesTotal() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D42-" + n, "深挖四十二租户" + n, "5PAE").getId();
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE8" + String.format("%02d", n));
        c.setName("导出客户" + n);
        c.setAdminAccount("d42cust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c = customerRepository.save(c);

        GenericFeeRecord r1 = genericFeeService.create(tid,
                new GenericFeeRecordService.CreateCommand(c.getId(), new BigDecimal("120.5"),
                        "USD", "头程海运费D42", null, null, LocalDate.now()), "op");
        GenericFeeRecord r2 = genericFeeService.create(tid,
                new GenericFeeRecordService.CreateCommand(c.getId(), new BigDecimal("-20.5"),
                        "USD", "冲减D42", null, null, LocalDate.now()), "op");
        Bill bill = billService.generateBill(tid, c.getId(), List.of(),
                List.of(r1.getId(), r2.getId()), "op");
        assertEquals(0, new BigDecimal("100.0000").compareTo(bill.getTotalAmount()));

        AsyncTask task = billService.exportBill(tid, bill.getId(), "op");
        assertEquals(AsyncTask.Status.SUCCESS, task.getStatus());
        assertEquals(2, task.getDocCount(), "导出计数须含通用费用行");
        String sheet = sheetXml(task.getFileContent());
        assertTrue(sheet.contains(r1.getDocNo()), "导出须含通用费用单号: " + sheet);
        assertTrue(sheet.contains(r2.getDocNo()), "导出须含冲减行单号");
        assertTrue(sheet.contains("头程海运费D42"), "导出须含通用费用备注");
        assertTrue(sheet.contains("120.5000") && sheet.contains("-20.5000"),
                "导出须含通用费用金额，明细和=总额 100");
    }

    @Test
    void bindTokenCleanupConfigured_dryRunDefault_terminalOnly() {
        int n = SEQ.incrementAndGet();
        long tid = 990_420_000L + n;
        Instant old = Instant.now().minusSeconds(40L * 24 * 3600);
        PdaBindToken expired = token(tid, "hash-d42-exp-" + n, old, null, null);
        PdaBindToken active = token(tid, "hash-d42-act-" + n,
                Instant.now().plusSeconds(3600), null, null);

        var result = pdaDeviceService.cleanupConfigured(tid, "scheduler");
        assertTrue(result.dryRun(), "调度清理 dry-run 默认开");
        assertEquals(1, result.candidates(), "只报终态过期件");
        assertEquals(0, result.deleted(), "dry-run 不真删");
        assertTrue(bindTokenRepository.findById(expired.getId()).isPresent());
        assertTrue(bindTokenRepository.findById(active.getId()).isPresent(), "活跃令牌永不删");
    }

    private PdaBindToken token(long tid, String hash, Instant expiresAt,
                               Instant consumedAt, Instant revokedAt) {
        PdaBindToken t = new PdaBindToken();
        t.setTenantId(tid);
        t.setWarehouseId(1L);
        t.setTokenHash(hash);
        t.setExpiresAt(expiresAt);
        t.setConsumedAt(consumedAt);
        t.setRevokedAt(revokedAt);
        t.setCreatedBy("op");
        t.setUpdatedBy("op");
        return bindTokenRepository.save(t);
    }

    private String sheetXml(byte[] xlsx) throws Exception {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(xlsx))) {
            var entry = zip.getNextEntry();
            while (entry != null) {
                if (entry.getName().endsWith("sheet1.xml")) {
                    return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
                entry = zip.getNextEntry();
            }
        }
        throw new AssertionError("xlsx 无 sheet1.xml");
    }
}
