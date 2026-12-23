package com.fleexspace.billing;

import com.fleexspace.billing.dashboard.DashboardFieldCatalog;
import com.fleexspace.billing.dashboard.DashboardService;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.repo.BillRepository;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十五轮·后端（backend/README §141）：看板「未计费费用」遇无币种 UNBILLED
 * 费用单不得整页崩；OMS 看板「账单未核销」不得含未审核账单（与 OMS 账单列表
 * 审核前不可见口径一致）。TDD 先红后绿。
 */
class DeepSweep15DashboardTest extends AbstractBillingTest {

    @Autowired
    private DashboardService dashboardService;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private BillRepository billRepository;

    @Test
    void unbilledNullCurrencyDoesNotCrashAndOmsBillExcludesUnreconciled() {
        WarehouseFixture fx = newWarehouseFixture("W1531");
        Customer customer = newCustomer();
        LocalDate today = LocalDate.now();

        FeeDocument doc = new FeeDocument();
        doc.setTenantId(TENANT);
        doc.setDocNo("FEE1531");
        doc.setSourceType(FeeDocument.SourceType.OUTBOUND);
        doc.setSourceId(1531L);
        doc.setCustomerId(customer.getId());
        doc.setWarehouseId(fx.warehouse().getId());
        doc.setTotalAmount(new BigDecimal("12.5000"));
        doc.setStatus(FeeDocument.Status.UNBILLED);
        doc.setBusinessDate(today);
        doc.setCurrency(null);
        doc.setCreatedBy(OPERATOR);
        doc.setUpdatedBy(OPERATOR);
        feeDocumentRepository.save(doc);

        Bill bill = new Bill();
        bill.setTenantId(TENANT);
        bill.setDocNo("BILL1531");
        bill.setCustomerId(customer.getId());
        bill.setWarehouseId(fx.warehouse().getId());
        bill.setCurrency("USD");
        bill.setPeriodStart(today.minusDays(30));
        bill.setPeriodEnd(today);
        bill.setTotalAmount(new BigDecimal("100.0000"));
        bill.setStatus(Bill.Status.UNRECONCILED);
        bill.setWrittenOffAmount(BigDecimal.ZERO);
        bill.setCreatedBy(OPERATOR);
        bill.setUpdatedBy(OPERATOR);
        billRepository.save(bill);

        DashboardService.Scope omsScope = new DashboardService.Scope(
                DashboardFieldCatalog.End.OMS, "CUSTOMER", null, customer.getId(),
                List.of(fx.warehouse().getId()), true, "oms1531");
        var values = dashboardService.values(TENANT, omsScope, today.minusDays(7), today,
                List.of("fee_unbilled_by_currency", "bill_unwritten_off_by_currency"));
        var unbilled = values.values().stream()
                .filter(v -> v.key().equals("fee_unbilled_by_currency")).findFirst().orElseThrow();
        assertTrue(unbilled.valuesByCurrency() == null || unbilled.valuesByCurrency().isEmpty()
                        || unbilled.valuesByCurrency().stream().noneMatch(c -> c.currency() == null),
                "无币种未计费单不得以 null 币种行呈现/崩溃");
        var unwritten = values.values().stream()
                .filter(v -> v.key().equals("bill_unwritten_off_by_currency")).findFirst().orElseThrow();
        assertTrue(unwritten.valuesByCurrency() == null || unwritten.valuesByCurrency().isEmpty(),
                "OMS 看板不得含未审核账单未核销额");

        // OMP 口径仍可见未审核账单
        DashboardService.Scope ompScope = new DashboardService.Scope(
                DashboardFieldCatalog.End.OMP, "ALL_TENANT", null, null, null, true, "omp1531");
        var ompValues = dashboardService.values(TENANT, ompScope, today.minusDays(7), today,
                List.of("bill_unwritten_off_by_currency"));
        var ompUnwritten = ompValues.values().get(0);
        assertEquals(1, ompUnwritten.valuesByCurrency().size());
        assertEquals(0, new BigDecimal("100.0000").compareTo(
                ompUnwritten.valuesByCurrency().get(0).amount()));
    }
}
