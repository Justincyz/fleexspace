package com.fleexspace.billing;

import com.fleexspace.billing.dashboard.DashboardFieldCatalog;
import com.fleexspace.billing.dashboard.DashboardService;
import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.BalanceLedgerService;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖十六轮·后端（backend/README §142）：已结算漏手动调整额、币种大小写拆行、
 * 看板 windowDays 未生效/参数未校验。TDD 先红后绿。
 */
class DeepSweep16BillingTest extends AbstractBillingTest {

    @Autowired
    private DashboardService dashboardService;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private BalanceLedgerService ledgerService;
    @Autowired
    private CustomerCreditService creditService;
    @Autowired
    private InventoryTransactionRepository txRepository;

    @Test
    void settledIncludesManualAdjustment() {
        WarehouseFixture fx = newWarehouseFixture("W1601");
        Customer customer = newCustomer();
        LocalDate today = LocalDate.now();

        // 计费 6.5 + 手动调整 12.5，出账后 total=19、settlement 仍为计费时点 6.5
        FeeDocument doc = new FeeDocument();
        doc.setTenantId(TENANT);
        doc.setDocNo("FEE1601");
        doc.setSourceType(FeeDocument.SourceType.OUTBOUND);
        doc.setSourceId(1601L);
        doc.setCustomerId(customer.getId());
        doc.setWarehouseId(fx.warehouse().getId());
        doc.setTotalAmount(new BigDecimal("19.0000"));
        doc.setSettlementAmount(new BigDecimal("6.5000"));
        doc.setStatus(FeeDocument.Status.POSTED);
        doc.setBusinessDate(today);
        doc.setCurrency("USD");
        doc.setCreatedBy(OPERATOR);
        doc.setUpdatedBy(OPERATOR);
        feeDocumentRepository.save(doc);

        DashboardService.Scope scope = new DashboardService.Scope(
                DashboardFieldCatalog.End.OMP, "ALL_TENANT", null, null, null, true, "omp1601");
        var values = dashboardService.values(TENANT, scope, today.minusDays(7), today,
                List.of("fee_settled_by_currency"));
        var settled = values.values().get(0).valuesByCurrency();
        assertEquals(1, settled.size());
        assertEquals(0, new BigDecimal("19.0000").compareTo(settled.get(0).amount()),
                "已结算须含手动调整额（账单总额口径）");
    }

    @Test
    void currencyCaseNormalizedAtEntriesAndLedger() {
        WarehouseFixture fx = newWarehouseFixture("W1602");
        Customer customer = newCustomer();

        PricingPlan plan = new PricingPlan();
        plan.setCode("QS1602");
        plan.setName("QS1602方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(customer.getId());
        plan.setWarehouseId(fx.warehouse().getId());
        plan.setCurrency(" usd ");
        plan.setValidFrom(LocalDate.of(2026, 1, 1));
        plan.setValidTo(LocalDate.of(2026, 12, 31));
        assertEquals("USD", planService.createPlan(TENANT, plan, OPERATOR).getCurrency(),
                "方案币种须规范化大写落库");

        ledgerService.post(TENANT, customer.getId(), "usd", BalanceFlow.Type.RECHARGE_CREDIT,
                new BigDecimal("100"), "TEST", 1L, "T1602", "充值", OPERATOR);
        assertEquals(0, new BigDecimal("100").compareTo(
                ledgerService.balanceOf(TENANT, customer.getId(), "USD")),
                "小写币种入账与大写查询须同一余额键");
        assertEquals(0, new BigDecimal("100").compareTo(
                ledgerService.balanceOf(TENANT, customer.getId(), "usd")));

        creditService.setCreditLimit(TENANT, customer.getId(), "usd",
                new BigDecimal("500"), null, OPERATOR);
        creditService.setCreditLimit(TENANT, customer.getId(), "USD",
                new BigDecimal("800"), null, OPERATOR);
        var limits = creditService.listCreditLimits(TENANT, customer.getId());
        assertEquals(1, limits.size(), "授信 usd/USD 不得拆两行");
        assertEquals("USD", limits.get(0).getCurrency());
        assertEquals(0, new BigDecimal("800").compareTo(limits.get(0).getLimitAmount()));
    }

    @Test
    void dashboardParamsValidatedAndWindowDaysEffective() {
        WarehouseFixture fx = newWarehouseFixture("W1603");
        Customer customer = newCustomer();

        // 参数校验：负 windowDays、未知参数、非法 feeCaliber 均拒绝保存
        assertThrows(BizException.class, () -> dashboardService.saveConfig(TENANT,
                DashboardFieldCatalog.End.OMP, "omp1603", List.of(new DashboardService.ConfigItem(
                        "inventory_turnover_rate", true, 1, Map.of("windowDays", -1)))));
        assertThrows(BizException.class, () -> dashboardService.saveConfig(TENANT,
                DashboardFieldCatalog.End.OMP, "omp1603", List.of(new DashboardService.ConfigItem(
                        "inventory_turnover_rate", true, 1, Map.of("bogusParam", 1)))));
        assertThrows(BizException.class, () -> dashboardService.saveConfig(TENANT,
                DashboardFieldCatalog.End.OMP, "omp1603", List.of(new DashboardService.ConfigItem(
                        "fee_incurred_by_currency", true, 1, Map.of("feeCaliber", "MAYBE")))));

        // 20 天前的出库扣减：默认 7 日区间不含，windowDays=30 配置下未给区间须生效
        InventoryTransaction tx = new InventoryTransaction();
        tx.setTenantId(TENANT);
        tx.setInventoryId(1603L);
        tx.setCustomerId(customer.getId());
        tx.setWarehouseId(fx.warehouse().getId());
        tx.setProductId(1603L);
        tx.setType(InventoryTransaction.TxType.DEDUCT_OUT);
        tx.setDocType("OUTBOUND");
        tx.setDocNo("OB1603");
        tx.setDeltaTotal(-9);
        tx.setDeltaAvailable(0);
        tx.setDeltaLocked(-9);
        tx.setOperator(OPERATOR);
        tx.setOccurredAt(Instant.now().minus(20, ChronoUnit.DAYS));
        txRepository.save(tx);

        dashboardService.saveConfig(TENANT, DashboardFieldCatalog.End.OMP, "omp1603",
                List.of(new DashboardService.ConfigItem("outbound_deducted_qty", true, 1,
                        Map.of("windowDays", 30))));
        DashboardService.Scope scope = new DashboardService.Scope(
                DashboardFieldCatalog.End.OMP, "ALL_TENANT", null, null, null, true, "omp1603");
        var values = dashboardService.values(TENANT, scope, null, null, null);
        assertEquals(0, new BigDecimal("9").compareTo(values.values().get(0).value()),
                "未给区间时 windowDays=30 须作为统计窗口生效");
    }
}
