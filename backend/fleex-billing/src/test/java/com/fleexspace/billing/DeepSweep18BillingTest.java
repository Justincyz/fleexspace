package com.fleexspace.billing;

import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.domain.PlanRentTable;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.GenericFeeRecordService;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.masterdata.domain.Customer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十八轮·计费/资金边界 + 审计完整性（backend/README §144）：账单汇集重复 id
 * 双计、微额舍入归零落单、核销舍入与零额账单出清、仓租未来日出单、
 * 账单生成/充值提交/仓租表保存审计缺口。TDD 先红后绿。
 */
class DeepSweep18BillingTest extends AbstractWp09Test {

    @Autowired
    private GenericFeeRecordService genericFeeService;

    private FeeDocument billedDoc(Customer c, String docNo, String total, String adjustment) {
        FeeDocument doc = new FeeDocument();
        doc.setTenantId(TENANT);
        doc.setDocNo(docNo);
        doc.setSourceType(FeeDocument.SourceType.OUTBOUND);
        doc.setSourceId(1801L);
        doc.setCustomerId(c.getId());
        doc.setWarehouseId(newWarehouseFixture("W" + docNo).warehouse().getId());
        doc.setTotalAmount(bd(total));
        doc.setSettlementAmount(bd(total).subtract(bd(adjustment)));
        doc.setStatus(FeeDocument.Status.BILLED);
        doc.setBusinessDate(LocalDate.now());
        doc.setCurrency("USD");
        doc.setCreatedBy(OPERATOR);
        doc.setUpdatedBy(OPERATOR);
        if (bd(adjustment).signum() != 0) {
            FeeDocumentLine line = new FeeDocumentLine();
            line.setTenantId(TENANT);
            line.setSide(FeeDocumentLine.Side.RECEIVABLE);
            line.setAdjustment(true);
            line.setFeeItemName("手动调整");
            line.setQty(1);
            line.setUnitPrice(bd(adjustment));
            line.setAmount(bd(adjustment));
            line.setCreatedBy(OPERATOR);
            line.setUpdatedBy(OPERATOR);
            doc.getLines().add(line);
            doc.setAdjusted(true);
        }
        return feeDocumentRepository.save(doc);
    }

    @Test
    void generateBillRejectsDuplicateIds() {
        Customer c = customerWithBalance("1000");
        FeeDocument doc = billedDoc(c, "FEE1801", "110", "10");
        assertThrows(BizException.class, () -> billService.generateBill(
                TENANT, c.getId(), List.of(doc.getId(), doc.getId()), OPERATOR),
                "同一费用单重复汇集须拒绝，不得总额翻倍/调整双扣");
        GenericFeeRecord r = genericFeeService.create(TENANT,
                new GenericFeeRecordService.CreateCommand(c.getId(), bd("50"), "USD",
                        "头程", null, null, null), OPERATOR);
        assertThrows(BizException.class, () -> billService.generateBill(
                TENANT, c.getId(), List.of(), List.of(r.getId(), r.getId()), OPERATOR),
                "同一通用费用重复汇集须拒绝，不得双过账");
        assertAmount("1000", balance(c));
    }

    @Test
    void tinyAmountsRoundingToZeroRejected() {
        Customer c = customerWithBalance("100");
        assertThrows(BizException.class, () -> rechargeService.submit(
                TENANT, c.getId(), "USD", bd("0.00001"), "S1802", null, OPERATOR),
                "充值微额舍入归零须拒绝，不得落 0 元待审核单");
        var order = rechargeService.submit(TENANT, c.getId(), "USD", bd("10"), "S1802b", null, OPERATOR);
        assertThrows(BizException.class, () -> rechargeService.correctBeforeAudit(
                TENANT, order.getId(), bd("0.00001"), null, OPERATOR),
                "审核前修正微额舍入归零须拒绝");
        FeeDocument doc = billedDoc(c, "FEE1802", "100", "0");
        assertThrows(BizException.class, () -> adjustmentService.addAdjustment(
                TENANT, doc.getId(), null, "微调", bd("0.00001"), OPERATOR),
                "调整微额舍入归零须拒绝，不得落 0 元调整行并锁死重算");
    }

    @Test
    void writeOffScalesFirstAndZeroBillClosesOnConfirm() {
        Customer c = customerWithBalance("1000");
        FeeDocument doc = billedDoc(c, "FEE1803", "10", "0");
        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);
        billService.auditBill(TENANT, bill.getId(), OPERATOR);
        billService.confirmBill(TENANT, bill.getId(), OPERATOR);
        assertThrows(BizException.class, () -> billService.writeOff(
                TENANT, bill.getId(), bd("0.00001"), OPERATOR),
                "核销微额舍入归零须拒绝，不得报成功无进展");
        Bill done = billService.writeOff(TENANT, bill.getId(), bd("9.99999"), OPERATOR);
        assertAmount("10.0000", done.getWrittenOffAmount());
        assertEquals(Bill.Status.WRITTEN_OFF, done.getStatus());

        FeeDocument zero = billedDoc(c, "FEE1803Z", "0", "0");
        Bill zeroBill = billService.generateBill(TENANT, c.getId(), List.of(zero.getId()), OPERATOR);
        billService.auditBill(TENANT, zeroBill.getId(), OPERATOR);
        Bill closed = billService.confirmBill(TENANT, zeroBill.getId(), OPERATOR);
        assertEquals(Bill.Status.WRITTEN_OFF, closed.getStatus(),
                "零额账单确认后须有出清路径（无应收直接核销关闭）");
    }

    @Test
    void rentFutureDateRejected() {
        assertThrows(BizException.class, () -> rentService.generateDailyRent(
                TENANT, LocalDate.now().plusDays(1), OPERATOR),
                "仓租日结未来日须拒绝，不得按今日库存提前扣款占位");
    }

    @Test
    void billGenerateRechargeSubmitRentTableAudited() {
        Customer c = customerWithBalance("1000");
        FeeDocument doc = billedDoc(c, "FEE1805", "10", "0");
        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);
        assertTrue(auditLogRepository.findAll().stream().anyMatch(a ->
                        "BILL_GENERATED".equals(a.getAction())
                                && String.valueOf(bill.getId()).equals(a.getTargetId())),
                "账单生成（汇集+过账）须留审计");
        var order = rechargeService.submit(TENANT, c.getId(), "USD", bd("10"), "S1805", null, OPERATOR);
        assertTrue(auditLogRepository.findAll().stream().anyMatch(a ->
                        "RECHARGE_SUBMITTED".equals(a.getAction())
                                && String.valueOf(order.getId()).equals(a.getTargetId())
                                && (a.getDetail() == null || !a.getDetail().contains("S1805"))),
                "充值提交须留审计且不落银行流水号");

        WarehouseFixture fx = newWarehouseFixture("W1805");
        PricingPlan plan = new PricingPlan();
        plan.setCode("QS1805");
        plan.setName("QS1805方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(c.getId());
        plan.setWarehouseId(fx.warehouse().getId());
        plan.setCurrency("USD");
        plan.setValidFrom(LocalDate.of(2026, 1, 1));
        plan.setValidTo(LocalDate.of(2026, 12, 31));
        plan = planService.createPlan(TENANT, plan, OPERATOR);
        rentService.saveRentTable(TENANT, plan.getId(), PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(1, null, Map.of(1, bd("1.0")))), OPERATOR);
        Long planId = plan.getId();
        assertTrue(auditLogRepository.findAll().stream().anyMatch(a ->
                        "RENT_TABLE_SAVED".equals(a.getAction())
                                && String.valueOf(planId).equals(a.getTargetId())),
                "仓租表保存（定价全量替换）须留审计");
    }
}
