package com.fleexspace.billing;

import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanRentTable;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.ChannelCoverage;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-09 收口杂项：充值全链（TC-WP09-007）、手动调整与出账过账（008）、物流费成本侧重放
 * （009 扩）、无方案费用单与重新计费（011 / TC-WP07-016 / 015）、舍入口径（012）、
 * 余额链复算（013）、前置计费执行编排与仓租按批次（TC-WP07-025 执行侧）、仓租汇集（014）。
 */
class BillingCloseoutTest extends AbstractWp09Test {

    @Autowired
    private ChannelCoverageRepository coverageRepository;

    // ---------------------------------------------------------------- 充值（TC-WP09-007）

    @Test
    void recharge_fullChain_currencyRequired_correctable_approvePosts_rejectDoesNot() {
        // 币种必选拦截
        Customer c0 = customerWithBalance("0");
        assertThrows(BizException.class,
                () -> rechargeService.submit(TENANT, c0.getId(), null, bd("10"), "S0", null, OMS_OPERATOR));
        assertThrows(BizException.class,
                () -> rechargeService.submit(TENANT, c0.getId(), "USD", bd("0"), "S0", null, OMS_OPERATOR));

        // −81.6 充 10 → −71.6（OCR 误读流水号审核前可改）
        Customer c = customerWithBalance("-81.6");
        RechargeOrder order = rechargeService.submit(TENANT, c.getId(), "USD", bd("10"),
                "OCR-误读流水号", "voucher-1.png", OMS_OPERATOR);
        assertEquals(RechargeOrder.Status.PENDING, order.getStatus());
        order = rechargeService.correctBeforeAudit(TENANT, order.getId(), null, "BANK-9981", OMS_OPERATOR);
        assertEquals("BANK-9981", order.getSerialNo());
        assertAmount("-81.6", balance(c)); // 未审核不入账
        order = rechargeService.approve(TENANT, order.getId(), OPERATOR);
        assertEquals(RechargeOrder.Status.APPROVED, order.getStatus());
        assertAmount("-71.6", balance(c));
        assertTrue(ledgerService.flowsForCustomer(TENANT, c.getId(), "USD").stream()
                .anyMatch(f -> f.getType() == BalanceFlow.Type.RECHARGE_CREDIT
                        && bd("10").compareTo(f.getAmount()) == 0
                        && bd("-71.6").compareTo(f.getBalanceAfter()) == 0));

        // −80.4 充 100 → 19.6，预警口径消退（OMS 实时比对同源 isWarning）
        Customer c2 = customerWithBalance("-80.4");
        c2.setWarningBalance(bd("0"));
        customerRepository.save(c2);
        assertTrue(balanceWarningService.isWarning(TENANT, c2.getId(), "USD"));
        RechargeOrder o2 = rechargeService.submit(TENANT, c2.getId(), "USD", bd("100"), "S2", null, OMS_OPERATOR);
        rechargeService.approve(TENANT, o2.getId(), OPERATOR);
        assertAmount("19.6", balance(c2));
        assertEquals(false, balanceWarningService.isWarning(TENANT, c2.getId(), "USD"));

        // 驳回：不入账、无回滚动作、终态不可再审
        Customer c3 = customerWithBalance("5");
        RechargeOrder o3 = rechargeService.submit(TENANT, c3.getId(), "USD", bd("50"), "S3", null, OMS_OPERATOR);
        o3 = rechargeService.reject(TENANT, o3.getId(), "凭证不清晰", OPERATOR);
        assertEquals(RechargeOrder.Status.REJECTED, o3.getStatus());
        assertAmount("5", balance(c3));
        Long o3Id = o3.getId();
        assertThrows(BizException.class, () -> rechargeService.approve(TENANT, o3Id, OPERATOR));
    }

    // ---------------------------------------------------------------- 手动调整（TC-WP09-008）

    @Test
    void manualAdjustment_postsAtBillGeneration_neverRecalculable_auditLogged() {
        var fx = newWarehouseFixture("W921");
        Customer c = customerWithBalance("100");
        qsPlan(c, fx, "QS-921");
        Product p = newProduct(c, "SKU-921", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-921");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");
        assertAmount("93.5000", balance(c));

        FeeItem hangItem = feeItemService.createFeeItem(TENANT,
                feeItem("挂单费", FeeItem.Category.VALUE_ADDED, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "12")))), OPERATOR);
        FeeItem returnItem = feeItemService.createFeeItem(TENANT,
                feeItem("退件接收费", FeeItem.Category.VALUE_ADDED, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "1.5")))), OPERATOR);

        var r1 = adjustmentService.addAdjustment(TENANT, doc.getId(), hangItem.getId(), null, bd("12"), OPERATOR);
        assertEquals("调整后不可重新计费", r1.warning()); // 调整前明示（返回值即 UI 确认文案来源）
        adjustmentService.addAdjustment(TENANT, doc.getId(), returnItem.getId(), null, bd("1.5"), OPERATOR);
        adjustmentService.addAdjustment(TENANT, doc.getId(), null, "燃油附加费调整", bd("0.5"), OPERATOR);
        doc = feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow();
        assertAmount("20.5000", doc.getTotalAmount()); // 6.5 + 12 + 1.5 + 0.5，OMS 侧金额同步
        assertTrue(doc.isAdjusted());
        // 调整金额出账前不扣余额（批次 I 口径）
        assertAmount("93.5000", balance(c));
        // OMP 操作日志全程留痕
        String adjustedDocNo = doc.getDocNo();
        assertTrue(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(
                        TENANT, "FEE_DOCUMENT_ADJUSTED").stream()
                .anyMatch(l -> adjustedDocNo.equals(l.getTargetId())));
        // 调整后不可重新计费（任务记录 FAILED + 原因）
        AsyncTask task = recalculationService.recalculate(TENANT, doc.getId(), OPERATOR);
        assertEquals(AsyncTask.Status.FAILED, task.getStatus());
        assertTrue(task.getFailureReason().contains("已手动调整"), task.getFailureReason());

        // 出账（账单生成）时合并过账：93.5 − 14 = 79.5，流水「费用补收」
        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR);
        assertAmount("79.5000", balance(c));
        assertTrue(ledgerService.flowsForCustomer(TENANT, c.getId(), "USD").stream()
                .anyMatch(f -> f.getType() == BalanceFlow.Type.ADJUSTMENT_CHARGE
                        && bd("-14").compareTo(f.getAmount()) == 0
                        && bill.getDocNo().equals(f.getRefDocNo())
                        && f.getNote().contains("费用补收")));
        // 已出账单据不可再调整
        Long postedDocId = doc.getId();
        assertThrows(BizException.class, () -> adjustmentService.addAdjustment(
                TENANT, postedDocId, null, "迟到调整", bd("1"), OPERATOR));
    }

    // ---------------------------------------------------------------- 物流费成本侧重放（TC-WP09-009 扩）

    @Test
    void freightCostReplay_payablePlanFreightLandsOnCostSide() {
        var fx = newWarehouseFixture("W922");
        Customer c = customerWithBalance("100");
        qsPlan(c, fx, "QS-922");
        // 应付方案：操作费成本 0.4/件 + 自有物流费（(0,1] 段价 2）
        PricingPlan payable = approvedPlan(c, fx.warehouse(), "QS-922-COST", PricingPlan.Type.PAYABLE,
                LocalDate.now().minusYears(1), LocalDate.now().plusYears(5)); // 相对有效期（深挖九十轮跨年夹具修复）
        FeeItem costItem = feeItemService.createFeeItem(TENANT,
                feeItem("出库操作费-成本", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "0.4")))), OPERATOR);
        planService.attachFeeItem(TENANT, payable.getId(), costItem.getId(),
                com.fleexspace.billing.domain.PlanFeeItem.AdjustmentType.NONE, null,
                com.fleexspace.billing.domain.PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        qsFreight(payable, CHANNEL, "2");

        Product p = newProduct(c, "SKU-922", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-922");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");
        assertAmount("6.5000", doc.getTotalAmount());
        assertEquals(FeeDocument.CostStatus.CALCULATED, doc.getCostStatus());
        // 成本 = 操作费成本 0.4 + 物流费重放 2 = 2.4000（WP-08 留项就此补齐）
        assertAmount("2.4000", doc.getCostTotalAmount());
        assertTrue(doc.getLines().stream().anyMatch(l -> l.getSide() == FeeDocumentLine.Side.COST
                && bd("2.0000").compareTo(l.getAmount()) == 0
                && l.getCalcTrace() != null && l.getCalcTrace().contains("成本侧物流费重放")));
    }

    // ---------------------------------------------------------------- 无方案与重新计费（TC-WP09-011 / TC-WP07-016 / TC-WP09-015）

    private InboundOrder receiveAndPutawayAll(WarehouseFixture fx, Customer customer,
                                              List<InboundService.LineSpec> lines, String trackingNo) {
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                trackingNo, fx.virtualLocation().getId(), lines), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        var orderLines = inboundLineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId());
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(order.getId(),
                orderLines.stream().map(l -> new InboundService.ReceiveLine(
                        l.getId(), lines.stream().filter(s -> s.productId().equals(l.getProductId()))
                                .findFirst().orElseThrow().forecastQty())).toList(), false), OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);
        putawayAll(fx, order);
        return order;
    }

    private void putawayAll(WarehouseFixture fx, InboundOrder order) {
        for (var putaway : putawayService.listPutawayOrders(TENANT, order.getId())) {
            for (var paLine : putawayService.listLines(TENANT, putaway.getId())) {
                putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(),
                        fx.positiveLocation().getId(), paLine.getPlannedQty() - paLine.getDoneQty(), OPERATOR);
            }
        }
    }

    @Test
    void noPlanDoc_staysUnbilledExplicit_thenRecalcAfterPlanAppears() {
        var fx = newWarehouseFixture("W923");
        Customer c = customerWithBalance("50");
        Product p = newProduct(c, "SKU-923", "1", null, null, null);
        InboundOrder order = receiveAndPutawayAll(fx, c,
                List.of(new InboundService.LineSpec(p.getId(), 4)), "TRK-923");
        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, order.getId());
        assertEquals(1, docs.size());
        FeeDocument doc = docs.get(0);
        // TC-WP09-011：无报价 → 单据生成但停「未计费、金额空」，状态明示、不过账、不消失
        assertEquals(FeeDocument.Status.UNBILLED, doc.getStatus());
        assertAmount("0", doc.getTotalAmount());
        assertTrue(doc.getLines().isEmpty());
        assertAmount("50", balance(c));
        assertTrue(ledgerService.flowsForCustomer(TENANT, c.getId()).isEmpty());

        // 补建方案后重新计费 → 转已计费、全额过账、任务成功（TC-WP09-015 任务字段一并断言）
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-923");
        FeeItem inFee = feeItemService.createFeeItem(TENANT,
                feeItem("入库操作费", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "0.5")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), inFee.getId(),
                com.fleexspace.billing.domain.PlanFeeItem.AdjustmentType.NONE, null,
                com.fleexspace.billing.domain.PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        AsyncTask task = recalculationService.recalculate(TENANT, doc.getId(), OPERATOR);
        assertEquals(AsyncTask.Status.SUCCESS, task.getStatus());
        assertEquals(AsyncTask.Type.RECALCULATION, task.getType());
        assertEquals(1, task.getDocCount());
        assertEquals(1, task.getSuccessCount());
        assertEquals(0, task.getFailureCount());
        assertEquals(OPERATOR, task.getCreatedBy());
        assertTrue(task.getDataSource().contains(doc.getDocNo()));
        doc = feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow();
        assertEquals(FeeDocument.Status.BILLED, doc.getStatus());
        assertAmount("2.0000", doc.getTotalAmount()); // 4 件 × 0.5
        assertAmount("48.0000", balance(c));
        // 重新计费任务页签可查
        assertTrue(taskCenterService.listTasks(TENANT, AsyncTask.Type.RECALCULATION).stream()
                .anyMatch(t -> t.getId().equals(task.getId())));
    }

    @Test
    void recalc_planNotCoveringBusinessDate_failsWithPlanNotFound() {
        var fx = newWarehouseFixture("W924");
        Customer c = customerWithBalance("50");
        Product p = newProduct(c, "SKU-924", "1", null, null, null);
        InboundOrder order = receiveAndPutawayAll(fx, c,
                List.of(new InboundService.LineSpec(p.getId(), 2)), "TRK-924");
        FeeDocument doc = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, order.getId()).get(0);
        // 把业务日期拨到 2026-03-01，方案只覆盖 6 月起 → 解析落空（TC-WP07-016 口径）
        doc.setBusinessDate(LocalDate.of(2026, 3, 1));
        feeDocumentRepository.save(doc);
        approvedPlan(c, fx.warehouse(), "QS-924", PricingPlan.Type.RECEIVABLE,
                LocalDate.of(2026, 6, 1), LocalDate.of(2026, 12, 31));
        AsyncTask task = recalculationService.recalculate(TENANT, doc.getId(), OPERATOR);
        assertEquals(AsyncTask.Status.FAILED, task.getStatus());
        assertEquals("未找到对应的方案", task.getFailureReason());
        assertEquals(1, task.getFailureCount());
        // 失败不改单据
        assertEquals(FeeDocument.Status.UNBILLED,
                feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow().getStatus());
    }

    @Test
    void recalc_priceChange_postsDeltaOnly() {
        var fx = newWarehouseFixture("W925");
        Customer c = customerWithBalance("100");
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-925");
        FeeItem item = feeItemService.createFeeItem(TENANT,
                feeItem("出库操作费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "1")))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                com.fleexspace.billing.domain.PlanFeeItem.AdjustmentType.NONE, null,
                com.fleexspace.billing.domain.PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        ChannelCoverage coverage = new ChannelCoverage();
        coverage.setTenantId(TENANT);
        coverage.setChannelCode(CHANNEL);
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(bd("70"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy(OPERATOR);
        coverage.setUpdatedBy(OPERATOR);
        coverageRepository.save(coverage);
        Product p = newProduct(c, "SKU-925", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-925");
        FeeDocument doc = runOutboundQuick(fx, c, p, 3, "90210");
        assertAmount("3.0000", doc.getTotalAmount());
        assertAmount("97.0000", balance(c));

        // 价格 1 → 2 后重新计费：总额 6.0000，只轧差 −3（不重复全额扣）
        FeeItem updated = feeItem("出库操作费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY);
        updated.setApplicableChannels(new java.util.HashSet<>(Set.of(FeeItem.ALL_CHANNELS)));
        feeItemService.updateFeeItem(TENANT, item.getId(), updated,
                List.of(rule(List.of(tier(null, null, "2")))), OPERATOR);
        AsyncTask task = recalculationService.recalculate(TENANT, doc.getId(), OPERATOR);
        assertEquals(AsyncTask.Status.SUCCESS, task.getStatus());
        doc = feeDocumentRepository.findByTenantIdAndId(TENANT, doc.getId()).orElseThrow();
        assertAmount("6.0000", doc.getTotalAmount());
        assertAmount("94.0000", balance(c));
        Long recalcDocId = doc.getId();
        String recalcDocNo = doc.getDocNo();
        assertTrue(ledgerService.flowsForCustomer(TENANT, c.getId(), "USD").stream()
                .anyMatch(f -> f.getType() == BalanceFlow.Type.RECALC_DELTA
                        && bd("-3").compareTo(f.getAmount()) == 0
                        && recalcDocId.equals(f.getRefId()) && recalcDocNo.equals(f.getRefDocNo())));
    }

    // ---------------------------------------------------------------- 舍入口径与余额链（TC-WP09-012 / 013）

    @Test
    void roundingCaliber_displayEqualsSettlementEqualsDeduction() {
        var fx = newWarehouseFixture("W926");
        Customer c = customerWithBalance("100");
        qsPlan(c, fx, "QS-926");
        Product p = newProduct(c, "SKU-926", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-926");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");
        // 口径（TC-WP09-012）：行金额 4 位显示；显示合计 = 结算金额 = 实际扣款，三值恒等
        BigDecimal lineSum = doc.getLines().stream()
                .filter(l -> l.getSide() == FeeDocumentLine.Side.RECEIVABLE)
                .map(FeeDocumentLine::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertTrue(doc.getLines().stream().allMatch(l -> l.getAmount().scale() <= 4));
        assertAmount("6.5000", lineSum);
        assertAmount("6.5000", doc.getTotalAmount());
        assertAmount("6.5000", doc.getSettlementAmount());
        assertAmount("93.5000", balance(c)); // 扣款与显示分毫不差
    }

    @Test
    void balanceChain_recomputable_omsOmpSameSource() {
        var fx = newWarehouseFixture("W927");
        Customer c = customerWithBalance("100");
        qsPlan(c, fx, "QS-927");
        Product p = newProduct(c, "SKU-927", "0.5", "10", "8", "5");
        stockUp(fx, c, p, 10, "SEED-927");
        FeeDocument doc = runOutboundQuick(fx, c, p, 1, "90210");           // −6.5
        adjustmentService.addAdjustment(TENANT, doc.getId(), null, "挂单费", bd("12"), OPERATOR);
        billService.generateBill(TENANT, c.getId(), List.of(doc.getId()), OPERATOR); // −12（出账过账）
        RechargeOrder r = rechargeService.submit(TENANT, c.getId(), "USD", bd("20"), "S927", null, OMS_OPERATOR);
        rechargeService.approve(TENANT, r.getId(), OPERATOR);               // +20

        List<BalanceFlow> flows = ledgerService.flowsForCustomer(TENANT, c.getId(), "USD");
        assertEquals(3, flows.size());
        assertEquals(BalanceFlow.Type.FEE_CHARGE, flows.get(0).getType());
        assertEquals(BalanceFlow.Type.ADJUSTMENT_CHARGE, flows.get(1).getType());
        assertEquals(BalanceFlow.Type.RECHARGE_CREDIT, flows.get(2).getType());
        // 登记小项清理（2026-12-13）：每条过账路径 refId/refDocNo 非空且指向正确单据
        // （费用单经 persist 增强过账此前 refId 为空——单据未落库即过账）。
        assertEquals(doc.getId(), flows.get(0).getRefId());
        assertEquals(doc.getDocNo(), flows.get(0).getRefDocNo());
        assertTrue(flows.stream().allMatch(f -> f.getRefId() != null && f.getRefDocNo() != null),
                flows.toString());
        // 逐笔复算：期初 100 + 逐笔变动 = 每笔 balanceAfter，末笔 = 当前余额
        BigDecimal running = bd("100");
        for (BalanceFlow f : flows) {
            running = running.add(f.getAmount());
            assertEquals(0, running.compareTo(f.getBalanceAfter()), "流水链断裂于 " + f.getId());
        }
        assertAmount("101.5000", balance(c));
        // OMS 与 OMP 同源同序（同一方法同一表，两次读取结果一致——不存在第二口径）
        List<BalanceFlow> omsView = ledgerService.flowsForCustomer(TENANT, c.getId(), "USD");
        assertEquals(flows.stream().map(BalanceFlow::getId).toList(),
                omsView.stream().map(BalanceFlow::getId).toList());
    }

    // ---------------------------------------------------------------- 前置计费与仓租（TC-WP07-025 执行侧 / TC-WP09-014）

    @Test
    void preCharge_generatesAndPostsAtReceivingCompletion_notTwiceAtPutaway() {
        var fx = newWarehouseFixture("W928");
        Customer a = customerWithBalance("100");
        Customer b = customerWithBalance("100");
        for (Customer cust : List.of(a, b)) {
            PricingPlan plan = approvedPlan(cust, fx.warehouse(), "QS-928-" + cust.getCode());
            FeeItem inFee = feeItemService.createFeeItem(TENANT,
                    feeItem("入库操作费", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                    List.of(rule(List.of(tier(null, null, "0.5")))), OPERATOR);
            planService.attachFeeItem(TENANT, plan.getId(), inFee.getId(),
                    com.fleexspace.billing.domain.PlanFeeItem.AdjustmentType.NONE, null,
                    com.fleexspace.billing.domain.PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        }
        billingSettingsService.updatePreCharge(TENANT, true, Set.of(a.getId()), OPERATOR);

        // A（名单内）：收货完成时点即生成 + 计费 + 过账（预扣）
        Product pa = newProduct(a, "SKU-928A", "1", null, null, null);
        InboundOrder orderA = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                a.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK-928A", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(pa.getId(), 10))), OMS_OPERATOR);
        inboundService.submit(TENANT, orderA.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, orderA.getId(), OPERATOR);
        var linesA = inboundLineRepository.findByTenantIdAndInboundOrderId(TENANT, orderA.getId());
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(orderA.getId(),
                List.of(new InboundService.ReceiveLine(linesA.get(0).getId(), 10)), false), OPERATOR);
        inboundService.finishReceiving(TENANT, orderA.getId(), OPERATOR);
        List<FeeDocument> docsA = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, orderA.getId());
        assertEquals(1, docsA.size()); // 上架尚未开始，单据已生成 = 前置时点证据
        assertEquals(FeeDocument.Status.BILLED, docsA.get(0).getStatus());
        assertAmount("5.0000", docsA.get(0).getTotalAmount());
        assertAmount("95.0000", balance(a));
        putawayAll(fx, orderA); // 上架完成不再重单、不再重扣（幂等 + 轧差口径）
        assertEquals(1, feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, orderA.getId()).size());
        assertAmount("95.0000", balance(a));

        // B（名单外）：收货完成无单，上架完成才生成（既有口径不变）
        Product pb = newProduct(b, "SKU-928B", "1", null, null, null);
        InboundOrder orderB = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                b.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK-928B", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(pb.getId(), 10))), OMS_OPERATOR);
        inboundService.submit(TENANT, orderB.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, orderB.getId(), OPERATOR);
        var linesB = inboundLineRepository.findByTenantIdAndInboundOrderId(TENANT, orderB.getId());
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(orderB.getId(),
                List.of(new InboundService.ReceiveLine(linesB.get(0).getId(), 10)), false), OPERATOR);
        inboundService.finishReceiving(TENANT, orderB.getId(), OPERATOR);
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, orderB.getId()).isEmpty());
        putawayAll(fx, orderB);
        assertEquals(1, feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, orderB.getId()).size());
        assertAmount("95.0000", balance(b));
    }

    @Test
    void rent_byActualBatches_postedAndBillable() {
        var fx = newWarehouseFixture("W929");
        Customer c = customerWithBalance("1000");
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-929");
        Map<Integer, BigDecimal> rates = new HashMap<>();
        for (int m = 1; m <= 12; m++) {
            rates.put(m, bd("0.5"));
        }
        rentService.saveRentTable(TENANT, plan.getId(), PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(1, null, rates)), OPERATOR);
        // 1 CBM/件，两批实际操作批次：11-20 ×2、12-01 ×3
        Product big = newProduct(c, "BIG-929", "5", "100", "100", "100");
        inventoryService.putaway(TENANT, new com.fleexspace.inventory.service.InventoryService.PutawayCommand(
                c.getId(), fx.warehouse().getId(), big.getId(), fx.positiveLocation().getId(),
                LocalDate.of(2026, 11, 20), null, com.fleexspace.inventory.domain.Inventory.Quality.POSITIVE,
                2, "TEST", "RENT-929A"), OPERATOR);
        inventoryService.putaway(TENANT, new com.fleexspace.inventory.service.InventoryService.PutawayCommand(
                c.getId(), fx.warehouse().getId(), big.getId(), fx.positiveLocation().getId(),
                LocalDate.of(2026, 12, 1), null, com.fleexspace.inventory.domain.Inventory.Quality.POSITIVE,
                3, "TEST", "RENT-929B"), OPERATOR);

        rentService.generateDailyRent(TENANT, LocalDate.of(2026, 12, 5), OPERATOR);
        FeeDocument rent = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(
                        TENANT, FeeDocument.SourceType.RENT, c.getId(),
                        fx.warehouse().getId() + "@2026-12-05#PRODUCT").orElseThrow();
        // (2 + 3) CBM × 0.5 = 2.5000；已计费未出账、已过账（TC-WP09-014 状态口径）
        assertAmount("2.5000", rent.getTotalAmount());
        assertEquals(FeeDocument.Status.BILLED, rent.getStatus());
        assertEquals(LocalDate.of(2026, 12, 5), rent.getBusinessDate());
        assertAmount("997.5000", balance(c));
        // 按实际操作批次计：留痕含两个批次日期（TC-WP07-025 仓租侧）
        String trace = rent.getLines().get(0).getCalcTrace();
        assertTrue(trace.contains("2026-11-20") && trace.contains("2026-12-01"), trace);
        // 进入账单汇集（TC-WP09-014 归集）
        assertTrue(billService.billableDocuments(TENANT, c.getId()).stream()
                .anyMatch(d -> d.getId().equals(rent.getId())));
        Bill bill = billService.generateBill(TENANT, c.getId(), List.of(rent.getId()), OPERATOR);
        assertAmount("2.5000", bill.getTotalAmount());
        assertEquals(FeeDocument.Status.POSTED,
                feeDocumentRepository.findByTenantIdAndId(TENANT, rent.getId()).orElseThrow().getStatus());
    }
}
