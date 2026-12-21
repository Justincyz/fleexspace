package com.fleexspace.app;

import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.repo.BillRepository;
import com.fleexspace.billing.service.BillService;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖四轮·后端：审计覆盖 + 调度/生成幂等兜底。
 * 实锤一：账单审核/确认/核销/废弃四动作无审计留痕（资金动作不可追溯）。
 * 实锤二：费用单生成全系先查后插去重（仓租日结调度+手动并发、入库/出库
 * 完成并发），DB 无来源唯一约束，并发可双单双扣。
 */
class DeepSweep4AuditAndFeeDocUniqueTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired BillService billService;
    @Autowired BillRepository billRepository;
    @Autowired FeeDocumentRepository feeDocumentRepository;
    @Autowired AuditLogRepository auditLogRepository;

    @Test
    void billMoneyActions_leaveAuditTrail() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D4-" + n, "深挖四租户" + n, "5PAE").getId();
        String admin = "d4-admin-" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "深挖四客户", "Owner Co.", "US", admin, "Init#9kQ2xYz",
                admin + "@example.com", "13800003333", true, Set.of(),
                admin + "@example.com", "13800003333"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");

        Bill bill = new Bill();
        bill.setTenantId(tid);
        bill.setDocNo("D4-BILL-" + n);
        bill.setCustomerId(c.getId());
        bill.setCurrency("USD");
        bill.setPeriodStart(LocalDate.of(2026, 12, 1));
        bill.setPeriodEnd(LocalDate.of(2026, 12, 31));
        bill.setTotalAmount(new BigDecimal("10.0000"));
        bill.setStatus(Bill.Status.UNRECONCILED);
        bill = billRepository.save(bill);

        billService.auditBill(tid, bill.getId(), "omp-op");
        billService.confirmBillForCustomer(tid, admin, bill.getId());
        billService.writeOff(tid, bill.getId(), new BigDecimal("10.0000"), "omp-op");

        assertEquals(1, auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(
                tid, "BILL_AUDITED").size());
        assertEquals(1, auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(
                tid, "BILL_CONFIRMED").size());
        assertEquals(1, auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(
                tid, "BILL_WRITTEN_OFF").size());
    }

    @Test
    void feeDocumentSourceKey_isUniqueInDatabase() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D4F-" + n, "深挖四费用租户" + n, "5PAE").getId();
        feeDocumentRepository.saveAndFlush(feeDoc(tid, "D4-FEE-1-" + n));
        assertThrows(DataIntegrityViolationException.class,
                () -> feeDocumentRepository.saveAndFlush(feeDoc(tid, "D4-FEE-2-" + n)));
    }

    private FeeDocument feeDoc(long tid, String docNo) {
        FeeDocument doc = new FeeDocument();
        doc.setTenantId(tid);
        doc.setDocNo(docNo);
        doc.setSourceType(FeeDocument.SourceType.RENT);
        doc.setSourceId(42L);
        doc.setSourceRef("1@2026-12-19#GOOD");
        doc.setCustomerId(42L);
        doc.setWarehouseId(1L);
        doc.setTotalAmount(new BigDecimal("1.0000"));
        doc.setStatus(FeeDocument.Status.BILLED);
        return doc;
    }
}
