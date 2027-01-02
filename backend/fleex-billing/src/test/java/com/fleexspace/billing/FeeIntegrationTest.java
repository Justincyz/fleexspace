package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.BillingFeeDocumentEnricher;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-07 端到端集成：方案驱动计算器替换 WP-04/WP-05 占位实现后的真实链路——
 * 入库上架完成 → 费用单实算（TC-WP04-008 合并金额 26.40 与 TC-WP07-011/015 构成对照）、
 * 出库完成 → 操作费实算 + 费用单双面（应付成本侧与「未计成本」标记，规格 §7.1 / 批次 M3）。
 */
class FeeIntegrationTest extends AbstractBillingTest {

    @Autowired
    private InboundService inboundService;
    @Autowired
    private PutawayService putawayService;
    @Autowired
    private InboundLineRepository lineRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private OutboundService outboundService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private OmsAccountService omsAccountService;
    @Autowired
    private BillingFeeDocumentEnricher enricher;
    @Autowired
    private com.fleexspace.outbound.repo.ChannelCoverageRepository coverageRepository;

    private FeeItem attach(PricingPlan plan, FeeItem item, List<FeeItemService.RuleDraft> rules) {
        FeeItem saved = feeItemService.createFeeItem(TENANT, item, rules, OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), saved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        return saved;
    }

    /** 整单收货（非箱）→ 全量上架完成，返回入库单。 */
    private InboundOrder receiveAndPutawayAll(WarehouseFixture fx, Customer customer,
                                              List<InboundService.LineSpec> lines, String trackingNo) {
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                trackingNo, fx.virtualLocation().getId(), lines), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        var orderLines = lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId());
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(order.getId(),
                orderLines.stream().map(l -> new InboundService.ReceiveLine(
                        l.getId(), lines.stream().filter(s -> s.productId().equals(l.getProductId()))
                                .findFirst().orElseThrow().forecastQty())).toList(), false), OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);
        for (var putaway : putawayService.listPutawayOrders(TENANT, order.getId())) {
            for (var paLine : putawayService.listLines(TENANT, putaway.getId())) {
                putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(),
                        fx.positiveLocation().getId(), paLine.getPlannedQty() - paLine.getDoneQty(), OPERATOR);
            }
        }
        return order;
    }

    @Test
    void tcWp04_008_inboundFeeComposition_2640_withTraceAndUncalculatedCostFlag() {
        var fx = newWarehouseFixture("W708");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-708-A");
        // 超SKU上架费：SKU 种数落 16–30 种档、$0.15/种（PER_UNIT × 种数）
        FeeItem skuFee = feeItem("超SKU上架费", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.SKU_KIND_COUNT);
        attach(plan, skuFee, List.of(rule(List.of(tier("15", "30", "0.15")))));
        // 散货卸货费：$2/合格箱（单箱 ≤50lb）
        FeeItem unload = feeItem("散货卸货费", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.ELIGIBLE_BOX_QTY);
        unload.setBoxWeightLimitLb(bd("50"));
        attach(plan, unload, List.of(rule(List.of(tier(null, null, "2")))));

        // 16 箱 / 16 种 SKU / 每箱 1 件：12 箱 10lb（合格）、4 箱 80lb（超限）
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                c.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.CARTON,
                "TRK-2640", fx.virtualLocation().getId(),
                java.util.stream.IntStream.rangeClosed(1, 16)
                        .mapToObj(i -> new InboundService.LineSpec(
                                newProduct(c, "SKU2640-" + i, i <= 12 ? "4.5359237" : "36.2873896",
                                        null, null, null).getId(), 1))
                        .toList()), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        var products = lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId());
        for (int i = 0; i < products.size(); i++) {
            inboundService.receiveBox(TENANT, order.getId(), "BOX2640-" + (i + 1),
                    products.get(i).getProductId(), 1, false, OPERATOR);
        }
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);
        for (var putaway : putawayService.listPutawayOrders(TENANT, order.getId())) {
            for (var paLine : putawayService.listLines(TENANT, putaway.getId())) {
                putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(),
                        fx.positiveLocation().getId(), paLine.getPlannedQty() - paLine.getDoneQty(), OPERATOR);
            }
        }

        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, order.getId());
        assertEquals(1, docs.size());
        FeeDocument doc = docs.get(0);
        // 合并金额锚点：超SKU上架费 16 × 0.15 = 2.40 + 散货卸货费 12 × 2 = 24.00 → 26.4000（偏差容忍 0）
        assertEquals(0, bd("26.4000").compareTo(doc.getTotalAmount()));
        assertEquals(plan.getId(), doc.getPlanId());
        var byName = new java.util.HashMap<String, FeeDocumentLine>();
        doc.getLines().forEach(l -> byName.put(l.getFeeItemName(), l));
        assertEquals(0, bd("2.4000").compareTo(byName.get("超SKU上架费").getAmount()));
        assertEquals(0, bd("24.0000").compareTo(byName.get("散货卸货费").getAmount()));
        assertTrue(byName.get("超SKU上架费").getCalcTrace().contains("落档"));
        // 无应付方案：成本未计费且明示原因，利润口径不可用（批次 M3）
        assertEquals(FeeDocument.CostStatus.NOT_CALCULATED, doc.getCostStatus());
        assertTrue(doc.getCostNote().contains("未计成本"));
        assertTrue(!enricher.profitOf(doc).costCalculated());
    }

    @Test
    void inboundFee_halfDollarPerPiece_qs26112100Style() {
        var fx = newWarehouseFixture("W719");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-719-A");
        attach(plan, feeItem("入库费", FeeItem.Category.INBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "0.5")))));
        Product heavy = newProduct(c, "HEAVY-719", "30", null, null, null);
        InboundOrder order = receiveAndPutawayAll(fx, c,
                List.of(new InboundService.LineSpec(heavy.getId(), 1)), "TRK-719");
        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, order.getId());
        assertEquals(1, docs.size());
        assertEquals(0, bd("0.5000").compareTo(docs.get(0).getTotalAmount()));
    }

    @Test
    void noPlan_inboundFeeDocStillGeneratedWithZeroAmount() {
        var fx = newWarehouseFixture("W720");
        Customer c = newCustomer();
        Product p = newProduct(c, "SKU-720", "1", null, null, null);
        InboundOrder order = receiveAndPutawayAll(fx, c,
                List.of(new InboundService.LineSpec(p.getId(), 2)), "TRK-720");
        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, order.getId());
        assertEquals(1, docs.size());
        assertEquals(0, BigDecimal.ZERO.compareTo(docs.get(0).getTotalAmount()));
        assertTrue(docs.get(0).getLines().isEmpty());
    }

    @Test
    void outboundOperationFee_withPayablePlan_costSideAndProfit() {
        var fx = newWarehouseFixture("W721");
        Customer c = newCustomer();
        c.getBalances().put("USD", bd("100"));
        c = customerRepository.save(c);
        omsAccountService.createAdminAccount(TENANT, c.getId(), c.getAdminAccount(),
                "Wp07Init!234", "wp07@example.com", "18900000001");
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-721-A");
        attach(plan, feeItem("出库操作费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "1")))));
        PricingPlan payable = approvedPlan(c, fx.warehouse(), "QS-721-COST", PricingPlan.Type.PAYABLE,
                LocalDate.now().minusYears(1), LocalDate.now().plusYears(5)); // 相对有效期（深挖九十轮跨年夹具修复）
        attach(payable, feeItem("出库操作费-成本", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "0.4")))));

        Product p = newProduct(c, "SKU-721", "0.5", "10", "8", "5");
        com.fleexspace.outbound.domain.ChannelCoverage coverage =
                new com.fleexspace.outbound.domain.ChannelCoverage();
        coverage.setTenantId(TENANT);
        coverage.setChannelCode("USPS");
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(bd("70"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy(OPERATOR);
        coverage.setUpdatedBy(OPERATOR);
        coverageRepository.save(coverage);
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                c.getId(), fx.warehouse().getId(), p.getId(), fx.positiveLocation().getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 10, "TEST", "SEED-721"), OPERATOR);
        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                c.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(p.getId(), 3))),
                c.getAdminAccount(), OMS_OPERATOR);
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.quickOutbound(TENANT, order.getId(), OPERATOR);

        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId());
        assertEquals(1, docs.size());
        FeeDocument doc = docs.get(0);
        // 应收：3 件 × $1 = 3.0000；成本：3 × $0.4 = 1.2000；利润 1.8000（双面同单）
        assertEquals(0, bd("3.0000").compareTo(doc.getTotalAmount()));
        assertEquals(FeeDocument.CostStatus.CALCULATED, doc.getCostStatus());
        assertEquals(0, bd("1.2000").compareTo(doc.getCostTotalAmount()));
        assertTrue(doc.getLines().stream().anyMatch(l -> l.getSide() == FeeDocumentLine.Side.COST
                && bd("1.2000").compareTo(l.getAmount()) == 0));
        var profit = enricher.profitOf(doc);
        assertTrue(profit.costCalculated());
        assertEquals(0, bd("1.8000").compareTo(profit.profit()));
    }
}
