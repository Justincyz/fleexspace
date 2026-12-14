package com.fleexspace.billing;

import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.service.GenericFeeRecordService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 通用费用记录（决策 D0003 / P0012 项三 c / 规格 §7.8）：
 * 创建只记账不扣款、校验全腿（金额/币种/关联单据存在性与归属）、作废终态、
 * 只含通用费用的账单独立出账过账、与费用单混合汇集、账单废弃回滚冲回、
 * 租户隔离。金额口径 D0008 行级 4 位舍入。
 */
class GenericFeeRecordTest extends AbstractWp09Test {

    @Autowired
    GenericFeeRecordService genericFeeService;

    private GenericFeeRecordService.CreateCommand cmd(Customer c, String amount, String currency) {
        return new GenericFeeRecordService.CreateCommand(c.getId(), bd(amount), currency,
                "头程海运费", null, null, null);
    }

    @Test
    void create_recordsOnly_noBalanceDeduction_untilBilled() {
        Customer c = customerWithBalance("1000");
        GenericFeeRecord r = genericFeeService.create(TENANT, cmd(c, "120.5", "usd"), OPERATOR);
        assertTrue(r.getDocNo().startsWith("GF"));
        assertEquals(GenericFeeRecord.Status.UNBILLED, r.getStatus());
        assertEquals("USD", r.getCurrency()); // 币种归一化大写
        assertAmount("120.5000", r.getAmount());
        assertEquals(LocalDate.now(), r.getBusinessDate());
        assertNull(r.getBillId());
        assertAmount("1000", balance(c)); // 未出账不扣款
        assertEquals(1, billService.billableGenericFeeRecords(TENANT, c.getId()).size());
        // 审计留痕
        assertTrue(auditLogRepository.findAll().stream()
                .anyMatch(a -> "GENERIC_FEE_RECORD_CREATE".equals(a.getAction())
                        && String.valueOf(r.getId()).equals(a.getTargetId())));
    }

    @Test
    void create_validation_amountCurrencyCustomer() {
        Customer c = customerWithBalance("100");
        // 金额为零拒绝；四舍五入后为零同样拒绝（D0008 行级 4 位）
        assertThrows(BizException.class, () -> genericFeeService.create(TENANT, cmd(c, "0", "USD"), OPERATOR));
        assertThrows(BizException.class, () -> genericFeeService.create(TENANT, cmd(c, "0.00001", "USD"), OPERATOR));
        // 5 位小数行级舍入 4 位
        GenericFeeRecord r = genericFeeService.create(TENANT, cmd(c, "10.12345", "USD"), OPERATOR);
        assertAmount("10.1235", r.getAmount());
        // 负金额可记（冲减类）
        GenericFeeRecord neg = genericFeeService.create(TENANT, cmd(c, "-3.25", "EUR"), OPERATOR);
        assertAmount("-3.2500", neg.getAmount());
        // 币种非法
        BizException e = assertThrows(BizException.class,
                () -> genericFeeService.create(TENANT, cmd(c, "1", "US"), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, e.errorCode());
        assertThrows(BizException.class, () -> genericFeeService.create(TENANT, cmd(c, "1", " "), OPERATOR));
        // 客户不存在 404
        BizException nf = assertThrows(BizException.class, () -> genericFeeService.create(TENANT,
                new GenericFeeRecordService.CreateCommand(999999L, bd("1"), "USD", null, null, null, null),
                OPERATOR));
        assertEquals(ErrorCode.NOT_FOUND, nf.errorCode());
    }

    @Test
    void create_relatedDoc_existenceAndOwnership() {
        var fx = newWarehouseFixture("WGF1");
        Customer c = customerWithBalance("1000");
        qsPlan(c, fx, "QS-GF1");
        Product p = newProduct(c, "SKU-GF1", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 5, "SEED-GF1");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");

        // 关联本客户费用单：放行
        GenericFeeRecord ok = genericFeeService.create(TENANT,
                new GenericFeeRecordService.CreateCommand(c.getId(), bd("50"), "USD", "头程分摊",
                        GenericFeeRecord.RelatedDocType.FEE_DOCUMENT, doc.getDocNo(), null), OPERATOR);
        assertEquals(doc.getDocNo(), ok.getRelatedDocNo());

        // 关联单据不存在 404
        BizException nf = assertThrows(BizException.class, () -> genericFeeService.create(TENANT,
                new GenericFeeRecordService.CreateCommand(c.getId(), bd("50"), "USD", null,
                        GenericFeeRecord.RelatedDocType.INBOUND_ORDER, "IB-NOT-EXIST", null), OPERATOR));
        assertEquals(ErrorCode.NOT_FOUND, nf.errorCode());

        // 关联他人单据拒绝
        Customer other = customerWithBalance("100");
        BizException ve = assertThrows(BizException.class, () -> genericFeeService.create(TENANT,
                new GenericFeeRecordService.CreateCommand(other.getId(), bd("50"), "USD", null,
                        GenericFeeRecord.RelatedDocType.FEE_DOCUMENT, doc.getDocNo(), null), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ve.errorCode());

        // 类型与单号只填一半拒绝
        assertThrows(BizException.class, () -> genericFeeService.create(TENANT,
                new GenericFeeRecordService.CreateCommand(c.getId(), bd("50"), "USD", null,
                        GenericFeeRecord.RelatedDocType.BILL, null, null), OPERATOR));
        assertThrows(BizException.class, () -> genericFeeService.create(TENANT,
                new GenericFeeRecordService.CreateCommand(c.getId(), bd("50"), "USD", null,
                        null, doc.getDocNo(), null), OPERATOR));
    }

    @Test
    void void_terminalState_billedBlocked() {
        Customer c = customerWithBalance("1000");
        GenericFeeRecord r = genericFeeService.create(TENANT, cmd(c, "80", "USD"), OPERATOR);
        GenericFeeRecord voided = genericFeeService.voidRecord(TENANT, r.getId(), "记错客户", OPERATOR);
        assertEquals(GenericFeeRecord.Status.VOIDED, voided.getStatus());
        assertEquals(OPERATOR, voided.getVoidedBy());
        assertNotNull(voided.getVoidedAt());
        assertEquals("记错客户", voided.getVoidReason());
        assertAmount("1000", balance(c)); // 作废不产生余额变动
        assertTrue(billService.billableGenericFeeRecords(TENANT, c.getId()).isEmpty());
        // 终态：重复作废拦截；记录仍可查（不物理删除）
        assertThrows(BizException.class, () -> genericFeeService.voidRecord(TENANT, r.getId(), null, OPERATOR));
        assertEquals(GenericFeeRecord.Status.VOIDED, genericFeeService.get(TENANT, r.getId()).getStatus());
        assertEquals(1, genericFeeService.list(TENANT, c.getId(), GenericFeeRecord.Status.VOIDED).size());

        // 已出账不可直接作废
        GenericFeeRecord r2 = genericFeeService.create(TENANT, cmd(c, "60", "USD"), OPERATOR);
        billService.generateBill(TENANT, c.getId(), List.of(), List.of(r2.getId()), OPERATOR);
        BizException e = assertThrows(BizException.class,
                () -> genericFeeService.voidRecord(TENANT, r2.getId(), null, OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, e.errorCode());
    }

    @Test
    void bill_genericOnly_postsCharge_writeOffSameAsFeeDocs() {
        Customer c = customerWithBalance("1000");
        GenericFeeRecord r1 = genericFeeService.create(TENANT,
                new GenericFeeRecordService.CreateCommand(c.getId(), bd("300"), "USD", "头程海运",
                        null, null, LocalDate.now().minusDays(5)), OPERATOR);
        GenericFeeRecord r2 = genericFeeService.create(TENANT, cmd(c, "25.5", "USD"), OPERATOR);

        // 只含通用费用的账单独立生成（无源单据头程费用出账）
        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(),
                List.of(r1.getId(), r2.getId()), OPERATOR);
        assertAmount("325.5000", bill.getTotalAmount());
        assertEquals("USD", bill.getCurrency());
        assertEquals(LocalDate.now().minusDays(5), bill.getPeriodStart());
        assertEquals(LocalDate.now(), bill.getPeriodEnd());
        assertNull(bill.getWarehouseId());
        assertAmount("674.5000", balance(c)); // 出账时点逐条过账扣款
        GenericFeeRecord billed = genericFeeService.get(TENANT, r1.getId());
        assertEquals(GenericFeeRecord.Status.BILLED, billed.getStatus());
        assertEquals(bill.getId(), billed.getBillId());
        assertEquals(2, billService.billGenericFeeRecords(TENANT, bill.getId()).size());
        List<BalanceFlow> charges = ledgerService.flowsForCustomer(TENANT, c.getId(), "USD").stream()
                .filter(f -> f.getType() == BalanceFlow.Type.GENERIC_FEE_CHARGE).toList();
        assertEquals(2, charges.size());
        assertEquals("GENERIC_FEE_RECORD", charges.get(0).getRefType());
        assertEquals(r1.getId(), charges.get(0).getRefId());
        assertEquals(r1.getDocNo(), charges.get(0).getRefDocNo());
        assertAmount("-300", charges.get(0).getAmount());

        // 核销口径与费用单一致：审核 → OMS 确认 → 核销
        billService.auditBill(TENANT, bill.getId(), OPERATOR);
        billService.confirmBill(TENANT, bill.getId(), OMS_OPERATOR);
        bill = billService.writeOff(TENANT, bill.getId(), bd("325.5"), OPERATOR);
        assertEquals(Bill.Status.WRITTEN_OFF, bill.getStatus());
    }

    @Test
    void bill_mixedWithFeeDocs_andDiscardRollsBack() {
        var fx = newWarehouseFixture("WGF2");
        Customer c = customerWithBalance("1000");
        qsPlan(c, fx, "QS-GF2");
        Product p = newProduct(c, "SKU-GF2", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 5, "SEED-GF2");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210"); // 6.5000 已计费过账
        assertAmount("993.5000", balance(c));
        GenericFeeRecord r = genericFeeService.create(TENANT, cmd(c, "100", "USD"), OPERATOR);

        // 币种不一致拦截
        GenericFeeRecord eur = genericFeeService.create(TENANT, cmd(c, "10", "EUR"), OPERATOR);
        assertThrows(BizException.class, () -> billService.generateBill(TENANT, c.getId(),
                List.of(doc.getId()), List.of(eur.getId()), OPERATOR));
        // 他人记录拦截
        Customer other = customerWithBalance("100");
        assertThrows(BizException.class, () -> billService.generateBill(TENANT, other.getId(),
                List.of(), List.of(r.getId()), OPERATOR));
        // 空汇集拦截
        assertThrows(BizException.class, () -> billService.generateBill(TENANT, c.getId(),
                List.of(), List.of(), OPERATOR));

        Bill bill = billService.generateBill(TENANT, c.getId(),
                List.of(doc.getId()), List.of(r.getId()), OPERATOR);
        assertAmount("106.5000", bill.getTotalAmount());
        assertEquals(fx.warehouse().getId(), bill.getWarehouseId()); // 仓维度只看费用单
        assertAmount("893.5000", balance(c));

        // 废弃账单：通用费用回滚未出账 + 等额冲回，余额回到生成前
        billService.discardBill(TENANT, bill.getId(), OPERATOR);
        GenericFeeRecord rolled = genericFeeService.get(TENANT, r.getId());
        assertEquals(GenericFeeRecord.Status.UNBILLED, rolled.getStatus());
        assertNull(rolled.getBillId());
        assertAmount("993.5000", balance(c));
        List<BalanceFlow> reversals = ledgerService.flowsForCustomer(TENANT, c.getId(), "USD").stream()
                .filter(f -> f.getType() == BalanceFlow.Type.GENERIC_FEE_REVERSAL).toList();
        assertEquals(1, reversals.size());
        assertAmount("100", reversals.get(0).getAmount());
        // 回滚后可作废、可重新汇集
        genericFeeService.voidRecord(TENANT, r.getId(), null, OPERATOR);
        assertEquals(GenericFeeRecord.Status.VOIDED, genericFeeService.get(TENANT, r.getId()).getStatus());
    }

    @Test
    void tenantIsolation() {
        Customer c = customerWithBalance("100");
        GenericFeeRecord r = genericFeeService.create(TENANT, cmd(c, "10", "USD"), OPERATOR);
        long otherTenant = TENANT + 999;
        BizException e = assertThrows(BizException.class, () -> genericFeeService.get(otherTenant, r.getId()));
        assertEquals(ErrorCode.NOT_FOUND, e.errorCode());
        assertTrue(genericFeeService.list(otherTenant, c.getId(), null).isEmpty());
        assertThrows(BizException.class, () -> genericFeeService.voidRecord(otherTenant, r.getId(), null, OPERATOR));
        assertThrows(BizException.class, () -> billService.generateBill(otherTenant, c.getId(),
                List.of(), List.of(r.getId()), OPERATOR));
    }
}
