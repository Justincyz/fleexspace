package com.fleexspace.billing;

import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-09 账单全链：一单到底黄金锚点 F-01/F-02（TC-WP09-001 ★ / 002）、账单生命周期与
 * 废弃回滚（003）、核销同步 OMS（004 ★）、按选中单据生成与分类汇总（005）、
 * 异步导出与文件名口径（006）、仓租单进入账单汇集（014，仓租出单本体在 BillingCloseoutTest）。
 */
class BillLifecycleTest extends AbstractWp09Test {

    /** TC-WP09-001 ★ + 003 + 004 ★：F-01（SKU01×1 → 90210 = 6.5000）一单到底逐值断言。 */
    @Test
    void f01_fullChain_billToWriteOff_omsSyncsWriteOff() {
        var fx = newWarehouseFixture("W901");
        Customer c = customerWithBalance("100");
        qsPlan(c, fx, "QS-901");
        Product p = newProduct(c, "MUSETESTSKU01", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-901");

        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");
        // 出库费 = 物流费 5 + 燃油 0.5 + 操作费 1 = 6.5000；已计费、已过账
        assertAmount("6.5000", doc.getTotalAmount());
        assertEquals(FeeDocument.Status.BILLED, doc.getStatus());
        assertEquals("USD", doc.getCurrency());
        assertAmount("6.5000", doc.getSettlementAmount());
        assertAmount("93.5000", balance(c));

        // 生成账单：费用单在生成时点转已出账（批次 C 口径）
        List<FeeDocument> billable = billService.billableDocuments(TENANT, c.getId());
        assertEquals(1, billable.size());
        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);
        Long billId = bill.getId();
        assertAmount("6.5000", bill.getTotalAmount());
        assertEquals(Bill.Status.UNRECONCILED, bill.getStatus());
        assertEquals(bill.getPeriodStart(), bill.getPeriodEnd()); // 单日账期
        FeeDocument posted = feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow();
        assertEquals(FeeDocument.Status.POSTED, posted.getStatus());
        assertEquals(bill.getId(), posted.getBillId());

        // OMS 审核前不可见（批次 M1）；OMP 列表可见
        assertTrue(billService.listForOms(TENANT, c.getId()).isEmpty());
        assertEquals(1, billService.listForOmp(TENANT, c.getId()).size());
        // 未审核不可确认、不可核销
        assertThrows(BizException.class, () -> billService.confirmBill(TENANT, billId, OMS_OPERATOR));
        assertThrows(BizException.class, () -> billService.writeOff(TENANT, billId, bd("6.5"), OPERATOR));

        // OMP 审核 → 对账中，OMS 可见
        bill = billService.auditBill(TENANT, billId, OPERATOR);
        assertEquals(Bill.Status.RECONCILING, bill.getStatus());
        assertEquals(1, billService.listForOms(TENANT, c.getId()).size());

        // OMS 确认 → 已对账（不可撤销：再次确认/审核均非法）
        bill = billService.confirmBill(TENANT, billId, OMS_OPERATOR);
        assertEquals(Bill.Status.RECONCILED, bill.getStatus());
        assertThrows(BizException.class, () -> billService.confirmBill(TENANT, billId, OMS_OPERATOR));
        assertThrows(BizException.class, () -> billService.discardBill(TENANT, billId, OPERATOR));

        // OMP 全额核销 → 已核销；核销状态与金额同步 OMS（TC-WP09-004 ★ 修正口径）
        bill = billService.writeOff(TENANT, billId, bd("6.5000"), OPERATOR);
        assertEquals(Bill.Status.WRITTEN_OFF, bill.getStatus());
        assertEquals(Bill.WriteOffState.FULL, bill.writeOffState());
        Bill omsView = billService.listForOms(TENANT, c.getId()).get(0);
        assertEquals(Bill.Status.WRITTEN_OFF, omsView.getStatus());
        assertAmount("6.5000", omsView.getWrittenOffAmount());
        assertEquals(Bill.WriteOffState.FULL, omsView.writeOffState());
    }

    /** TC-WP09-002 + 003 部分核销：F-02（HEAVY 35kg = 34.0000）+ 部分核销状态机。 */
    @Test
    void f02_heavy34_partialWriteOff() {
        var fx = newWarehouseFixture("W902");
        Customer c = customerWithBalance("1000");
        qsPlan(c, fx, "QS-902");
        Product heavy = newProduct(c, "MUSETESTSKU04-HEAVY", "35", "50", "40", "30");
        stockUp(fx, c, heavy, 3, "SEED-902");

        FeeDocument doc = runOutboundQuick(fx, c, heavy, 1, "90210");
        // 段封顶 20（30kg 段）+ 续重 5kg×2 = 30 基础运费；燃油 10% = 3；操作费 1 → 34.0000
        assertAmount("34.0000", doc.getTotalAmount());
        assertAmount("966.0000", balance(c));

        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);
        assertAmount("34.0000", bill.getTotalAmount());
        billService.auditBill(TENANT, bill.getId(), OPERATOR);
        billService.confirmBill(TENANT, bill.getId(), OMS_OPERATOR);
        // 部分核销：状态保持已对账、核销进度 PARTIAL 且同步 OMS
        bill = billService.writeOff(TENANT, bill.getId(), bd("10"), OPERATOR);
        assertEquals(Bill.Status.RECONCILED, bill.getStatus());
        assertEquals(Bill.WriteOffState.PARTIAL, bill.writeOffState());
        assertAmount("10.0000", billService.listForOms(TENANT, c.getId()).get(0).getWrittenOffAmount());
        // 超额核销拦截
        Long billId2 = bill.getId();
        assertThrows(BizException.class, () -> billService.writeOff(TENANT, billId2, bd("24.0001"), OPERATOR));
        // 核满 → 已核销
        bill = billService.writeOff(TENANT, bill.getId(), bd("24"), OPERATOR);
        assertEquals(Bill.Status.WRITTEN_OFF, bill.getStatus());
        assertEquals(Bill.WriteOffState.FULL, bill.writeOffState());
    }

    /** TC-WP09-003 废弃分支：费用单回滚已计费、可再汇集；已废弃账单 OMS 不可见。 */
    @Test
    void discardBill_rollsBackFeeDocuments() {
        var fx = newWarehouseFixture("W903");
        Customer c = customerWithBalance("100");
        qsPlan(c, fx, "QS-903");
        Product p = newProduct(c, "SKU-903", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-903");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");

        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);
        billService.discardBill(TENANT, bill.getId(), OPERATOR);
        FeeDocument rolled = feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow();
        assertEquals(FeeDocument.Status.BILLED, rolled.getStatus());
        assertEquals(null, rolled.getBillId());
        assertTrue(billService.listForOms(TENANT, c.getId()).isEmpty());
        // 回滚后可重新汇集生成新账单
        Bill regenerated = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);
        assertAmount("6.5000", regenerated.getTotalAmount());
    }

    /**
     * QA 第 13 轮 S3-1 组合路径（TC-WP09-003 × 008）：含手动调整行的账单废弃——
     * 调整过账等额冲回（ADJUSTMENT_REVERSAL 与 ADJUSTMENT_CHARGE 等额反向）、
     * 余额回到废弃前值、费用单回滚已计费。既有废弃用例用无调整单据、调整用例未走到废弃，本例合验。
     */
    @Test
    void discardBill_withAdjustments_reversesPosting_restoresBalanceAndDocStatus() {
        var fx = newWarehouseFixture("W930");
        Customer c = customerWithBalance("100");
        qsPlan(c, fx, "QS-930");
        Product p = newProduct(c, "SKU-930", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-930");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");
        // 废弃前基准余额：费用计费已过账（100 − 6.5），调整尚未过账
        assertAmount("93.5000", balance(c));

        FeeItem hangItem = feeItemService.createFeeItem(TENANT,
                feeItem("挂单费", FeeItem.Category.VALUE_ADDED, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "12")))), OPERATOR);
        adjustmentService.addAdjustment(TENANT, doc.getId(), hangItem.getId(), null, bd("12"), OPERATOR);
        adjustmentService.addAdjustment(TENANT, doc.getId(), null, "燃油附加费调整", bd("0.5"), OPERATOR);
        doc = feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow();
        assertAmount("19.0000", doc.getTotalAmount()); // 6.5 + 12 + 0.5
        assertTrue(doc.isAdjusted());
        assertAmount("93.5000", balance(c)); // 调整金额出账前不扣余额

        // 生成账单：调整合并过账 −12.5，余额 93.5 → 81
        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);
        assertAmount("81.0000", balance(c));
        BalanceFlow charge = ledgerService.flowsForCustomer(TENANT, c.getId(), "USD").stream()
                .filter(f -> f.getType() == BalanceFlow.Type.ADJUSTMENT_CHARGE)
                .findFirst().orElseThrow();
        assertAmount("-12.5", charge.getAmount());
        assertEquals(bill.getDocNo(), charge.getRefDocNo());
        FeeDocument posted = feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow();
        assertEquals(FeeDocument.Status.POSTED, posted.getStatus());

        // 废弃账单：调整过账等额冲回、余额回到废弃前值、费用单回滚已计费
        billService.discardBill(TENANT, bill.getId(), OPERATOR);
        assertEquals(Bill.Status.DISCARDED, billService.getBill(TENANT, bill.getId()).getStatus());
        List<BalanceFlow> reversals = ledgerService.flowsForCustomer(TENANT, c.getId(), "USD").stream()
                .filter(f -> f.getType() == BalanceFlow.Type.ADJUSTMENT_REVERSAL)
                .toList();
        assertEquals(1, reversals.size());
        BalanceFlow reversal = reversals.get(0);
        assertAmount("12.5", reversal.getAmount());
        assertAmount("0", charge.getAmount().add(reversal.getAmount())); // 与调整过账等额反向、净额为零
        assertEquals("BILL", reversal.getRefType());
        assertEquals(bill.getId(), reversal.getRefId());
        assertEquals(bill.getDocNo(), reversal.getRefDocNo());
        assertAmount("93.5000", reversal.getBalanceAfter());
        assertAmount("93.5000", balance(c)); // 余额回到废弃前值（账单生成前）
        FeeDocument rolled = feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow();
        assertEquals(FeeDocument.Status.BILLED, rolled.getStatus());
        assertEquals(null, rolled.getBillId());
    }

    /** TC-WP09-005：按选中单据生成（6 单汇集、单日账期、分类汇总逐项核）。 */
    @Test
    void generateBill_selectedDocuments_categorySums() {
        var fx = newWarehouseFixture("W905");
        Customer c = customerWithBalance("1000");
        qsPlan(c, fx, "QS-905");
        Product p = newProduct(c, "SKU-905", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-905");
        List<Long> docIds = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            docIds.add(runOutboundQuick(fx, c, p, 1, "90210").getId());
        }
        Bill bill = billService.generateBill(TENANT, c.getId(), docIds, OPERATOR);
        assertAmount("39.0000", bill.getTotalAmount()); // 6 × 6.5000
        assertEquals(bill.getPeriodStart(), bill.getPeriodEnd());
        List<FeeDocument> docs = billService.billDocuments(TENANT, bill.getId());
        assertEquals(6, docs.size());
        // 分类汇总：物流费 5×6=30 / 燃油 0.5×6=3 / 操作费 1×6=6
        BigDecimal freight = sumLines(docs, "QS物流费");
        BigDecimal fuel = sumLines(docs, "燃油附加费");
        BigDecimal op = sumLines(docs, "出库操作费");
        assertAmount("30.0000", freight);
        assertAmount("3.0000", fuel);
        assertAmount("6.0000", op);
        // 余额：1000 − 39 = 961（计费时点已过账，生成账单不再重复扣）
        assertAmount("961.0000", balance(c));
        // 跨客户单据不可汇集
        Customer other = customerWithBalance("100");
        assertThrows(BizException.class, () -> billService.generateBill(TENANT, other.getId(), docIds, OPERATOR));
    }

    private BigDecimal sumLines(List<FeeDocument> docs, String feeItemName) {
        return docs.stream().flatMap(d -> d.getLines().stream())
                .filter(l -> feeItemName.equals(l.getFeeItemName()))
                .map(com.fleexspace.inbound.domain.FeeDocumentLine::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** TC-WP09-006：导出走任务中心、文件名口径、文件可下载；失败留记录与原因（与 TC-WP09-015 联动）。 */
    @Test
    void exportBill_taskRecordFileNameAndFailureRecord() {
        var fx = newWarehouseFixture("W906");
        Customer c = customerWithBalance("100");
        qsPlan(c, fx, "QS-906");
        Product p = newProduct(c, "SKU-906", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-906");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");
        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);

        AsyncTask task = billService.exportBill(TENANT, bill.getId(), OPERATOR);
        assertEquals(AsyncTask.Status.SUCCESS, task.getStatus());
        assertEquals(AsyncTask.Type.BILL_EXPORT, task.getType());
        assertTrue(task.getFileName().matches(
                "Bill_" + c.getCode() + "_\\d{4}-\\d{2}-\\d{2}~\\d{4}-\\d{2}-\\d{2}_\\d{14}\\.xlsx"),
                task.getFileName());
        assertTrue(task.getFileContent() != null && task.getFileContent().length > 100);
        assertEquals('P', (char) task.getFileContent()[0]); // 真实 xlsx（zip）字节
        assertEquals('K', (char) task.getFileContent()[1]);
        assertEquals(1, task.getDocCount());
        assertEquals(OPERATOR, task.getCreatedBy());

        // 不存在的账单导出 → 失败任务留记录与原因，不抛异常吞没
        AsyncTask failed = billService.exportBill(TENANT, 999999L, OPERATOR);
        assertEquals(AsyncTask.Status.FAILED, failed.getStatus());
        assertTrue(failed.getFailureReason() != null && failed.getFailureReason().contains("账单不存在"));
        assertEquals(1, failed.getFailureCount());
        // 任务列表页签可查两条
        assertTrue(taskCenterService.listTasks(TENANT, AsyncTask.Type.BILL_EXPORT).size() >= 2);
    }

    /**
     * 账单生成日期持久化（规格 §9.1，契约 OMP v1.0.29，frontend §53 登记销项）：
     * 显式选定日期落库可回读；省略 = 服务端当日；未来日拒绝且不生成账单。
     */
    @Test
    void generateBill_generateDatePersisted_defaultToday_futureRejected() {
        var fx = newWarehouseFixture("W907");
        Customer c = customerWithBalance("100");
        qsPlan(c, fx, "QS-907");
        Product p = newProduct(c, "SKU-907", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-907");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");

        // 未来日拒绝（允许选今日为界），费用单仍可出账、未生成账单
        BizException future = assertThrows(BizException.class, () -> billService.generateBill(
                TENANT, c.getId(), List.of(doc.getId()), List.of(),
                LocalDate.now().plusDays(1), OPERATOR));
        assertTrue(future.getMessage().contains("账单生成日期不能晚于今日"), future.getMessage());
        assertTrue(billService.listForOmp(TENANT, c.getId()).isEmpty());

        // 显式选定过去日期：落库并经读面回读一致
        LocalDate chosen = LocalDate.now().minusDays(3);
        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), List.of(),
                chosen, OPERATOR);
        assertEquals(chosen, bill.getGenerateDate());
        assertEquals(chosen, billService.getBill(TENANT, bill.getId()).getGenerateDate());
        assertEquals(chosen, billService.listForOmp(TENANT, c.getId()).get(0).getGenerateDate());

        // 省略生成日期 = 服务端当日（废弃后同单重生成）
        billService.discardBill(TENANT, bill.getId(), OPERATOR);
        Bill regenerated = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);
        assertEquals(LocalDate.now(), regenerated.getGenerateDate());
    }
}
