package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.service.FreightCalculationService;
import com.fleexspace.billing.freight.service.FreightFacts;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.PutawayLineRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.service.InboundFeeCalculator;
import com.fleexspace.inbound.service.FeeDocumentEnricher;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundLineRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.OutboundParcelRepository;
import com.fleexspace.outbound.service.OutboundFeeCalculator;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * 费用单双面增强（规格 §7.1，WP-07；WP-09 扩过账与物流费成本侧）：
 * 费用单落库前由 FeeDocumentService 回调——
 * 1. 回填业务日期与定价方案（planId 落痕）；
 * 2. 应收侧定格（WP-09）：命中应收方案即转「已计费」——落币种（方案币种）与结算金额
 *    （= 应收行金额之和），并经 BalanceLedgerService 过账客户余额 + 写资金流水；
 *    无方案则保持「未计费」、金额空、不过账（TC-WP09-011：不得静默消失或误标 0 元已计费，
 *    后续补方案经重新计费转已计费）；
 * 3. 成本侧计价：按生效应付方案以同一计费事实重演操作费（WP-07）+ 物流费（WP-09 补齐
 *    WP-08 留项：出库单按应付方案重演运费/附加费/燃油/税费行），成本行以 side=COST 落同一单据；
 * 4. 无生效应付方案时：成本保持未计费并标注「未计成本」原因——利润口径据此禁用，
 *    禁止把收入当利润展示（批次 M3 实测教训）。
 */
@Component
public class BillingFeeDocumentEnricher implements FeeDocumentEnricher {

    public static final String COST_NOT_CALCULATED_NOTE = "未计成本：无生效应付方案，利润口径不可用（不得以收入充利润）";

    private final PricingPlanService planService;
    private final FeeCalculationService calculationService;
    private final FreightCalculationService freightCalculationService;
    private final BillingFactsFactory factsFactory;
    private final BalanceLedgerService ledgerService;
    private final InboundOrderRepository inboundOrderRepository;
    private final InboundLineRepository inboundLineRepository;
    private final OutboundOrderRepository outboundOrderRepository;
    private final OutboundLineRepository outboundLineRepository;
    private final OutboundParcelRepository outboundParcelRepository;
    private final ReturnLineRepository returnLineRepository;
    private final PutawayOrderRepository putawayOrderRepository;
    private final PutawayLineRepository putawayLineRepository;
    private final com.fleexspace.inbound.repo.ReturnOrderRepository returnOrderRepository;
    private final com.fleexspace.inbound.repo.DefectiveDisposalRepository defectiveDisposalRepository;
    private final com.fleexspace.inbound.repo.ExceptionParcelRepository exceptionParcelRepository;
    private final com.fleexspace.inbound.repo.DispositionStateRepository dispositionStateRepository;
    private final com.fleexspace.platform.service.WarningEventService warningEventService;

    public BillingFeeDocumentEnricher(PricingPlanService planService,
                                      FeeCalculationService calculationService,
                                      FreightCalculationService freightCalculationService,
                                      BillingFactsFactory factsFactory,
                                      BalanceLedgerService ledgerService,
                                      InboundOrderRepository inboundOrderRepository,
                                      InboundLineRepository inboundLineRepository,
                                      OutboundOrderRepository outboundOrderRepository,
                                      OutboundLineRepository outboundLineRepository,
                                      OutboundParcelRepository outboundParcelRepository,
                                      ReturnLineRepository returnLineRepository,
                                      PutawayOrderRepository putawayOrderRepository,
                                      PutawayLineRepository putawayLineRepository,
                                      com.fleexspace.inbound.repo.ReturnOrderRepository returnOrderRepository,
                                      com.fleexspace.inbound.repo.DefectiveDisposalRepository defectiveDisposalRepository,
                                      com.fleexspace.inbound.repo.ExceptionParcelRepository exceptionParcelRepository,
                                      com.fleexspace.inbound.repo.DispositionStateRepository dispositionStateRepository,
                                      com.fleexspace.platform.service.WarningEventService warningEventService) {
        this.planService = planService;
        this.calculationService = calculationService;
        this.freightCalculationService = freightCalculationService;
        this.factsFactory = factsFactory;
        this.ledgerService = ledgerService;
        this.inboundOrderRepository = inboundOrderRepository;
        this.inboundLineRepository = inboundLineRepository;
        this.outboundOrderRepository = outboundOrderRepository;
        this.outboundLineRepository = outboundLineRepository;
        this.outboundParcelRepository = outboundParcelRepository;
        this.returnLineRepository = returnLineRepository;
        this.putawayOrderRepository = putawayOrderRepository;
        this.putawayLineRepository = putawayLineRepository;
        this.returnOrderRepository = returnOrderRepository;
        this.defectiveDisposalRepository = defectiveDisposalRepository;
        this.exceptionParcelRepository = exceptionParcelRepository;
        this.dispositionStateRepository = dispositionStateRepository;
        this.warningEventService = warningEventService;
    }

    @Override
    public void enrich(FeeDocument doc, String operator) {
        Long tenantId = doc.getTenantId();
        if (doc.getSourceType() == FeeDocument.SourceType.RENT) {
            return; // 仓租单由 RentService 直接落库并自带口径（含 WP-09 过账），不走本增强
        }
        LocalDate businessDate = doc.getBusinessDate();
        if (businessDate == null) {
            businessDate = factsFactory.businessDate(tenantId, doc.getWarehouseId());
            doc.setBusinessDate(businessDate);
        }
        // 应收方案落痕 + 已计费定格 + 过账（WP-09）
        PricingPlanService.PlanResolution receivable = planService.resolvePlan(tenantId,
                doc.getCustomerId(), doc.getWarehouseId(), PricingPlan.Type.RECEIVABLE, businessDate);
        if (receivable.kind() == PricingPlanService.ResolutionKind.FOUND) {
            doc.setPlanId(receivable.plan().getId());
            doc.setCurrency(receivable.plan().getCurrency());
            // 深挖二十三轮生成侧未定价门控（§145 登记）：此前 UNZONED/OVERWEIGHT
            // 静默丢物流费行、单据照常 BILLED 过账漏收无落点（提交校验覆盖源为
            // 全租户并集、校验/生成计费重不同源、提交后改配置三路可达）。现以
            // 同源事实复算：未定价保留方案落痕与操作费行、不转 BILLED 不过账
            // （沿无方案 UNBILLED 先例），落 FREIGHT_UNPRICED 预警；配置修正后
            // 重新计费全额过账出清。NO_FREIGHT（未挂渠道）维持合法不计。
            if (doc.getSourceType() == FeeDocument.SourceType.OUTBOUND) {
                RebuiltFacts rebuilt = rebuildFacts(doc);
                if (rebuilt != null && rebuilt.freightFacts() != null) {
                    FreightCalculationService.FreightResult freight = freightCalculationService
                            .calculate(tenantId, receivable.plan(), rebuilt.freightFacts());
                    if (freight.status() == FreightCalculationService.Status.UNZONED
                            || freight.status() == FreightCalculationService.Status.OVERWEIGHT) {
                        recordFreightUnpriced(doc, freight);
                        enrichCostSide(doc, operator);
                        return;
                    }
                }
            }
            BigDecimal settlement = doc.getLines().stream()
                    .filter(l -> l.getSide() != FeeDocumentLine.Side.COST)
                    .map(FeeDocumentLine::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(4, RoundingMode.HALF_UP);
            doc.setSettlementAmount(settlement);
            doc.setStatus(FeeDocument.Status.BILLED);
            ledgerService.postFeeCharge(tenantId, doc, operator);
        }
        enrichCostSide(doc, operator);
    }

    /** 未定价预警落点（异常必有落点）：同费用单未处理预警去重。 */
    private void recordFreightUnpriced(FeeDocument doc,
                                       FreightCalculationService.FreightResult freight) {
        String key = "feeDoc=" + doc.getDocNo();
        boolean already = warningEventService.listByCustomer(doc.getTenantId(), doc.getCustomerId())
                .stream().anyMatch(w -> "FREIGHT_UNPRICED".equals(w.getWarningType())
                        && !w.isHandled() && w.getMessage() != null
                        && w.getMessage().contains(key));
        if (already) {
            return;
        }
        warningEventService.record(doc.getTenantId(), "FREIGHT_UNPRICED", doc.getCustomerId(),
                "出库物流费未定价（" + freight.status() + "）" + key
                        + " outboundId=" + doc.getSourceId()
                        + " warnings=" + freight.warnings()
                        + "（费用单保持未计费未过账，修正分区/段表配置后重新计费出清）");
    }

    /**
     * 成本侧计价（应付方案重演）：操作费 + 出库物流费，成本行 side=COST 追加到同一单据。
     * 独立成方法供重新计费（FeeDocumentRecalculationService）复用同一口径。
     * 调用前单据应收行须已就位；本方法只追加成本行并回填 costTotalAmount/costStatus/costNote。
     */
    public void enrichCostSide(FeeDocument doc, String operator) {
        Long tenantId = doc.getTenantId();
        if (doc.getSourceType() == FeeDocument.SourceType.RENT) {
            return;
        }
        LocalDate businessDate = doc.getBusinessDate() != null ? doc.getBusinessDate()
                : factsFactory.businessDate(tenantId, doc.getWarehouseId());
        PricingPlanService.PlanResolution payable = planService.resolvePlan(tenantId,
                doc.getCustomerId(), doc.getWarehouseId(), PricingPlan.Type.PAYABLE, businessDate);
        if (payable.kind() != PricingPlanService.ResolutionKind.FOUND) {
            doc.setCostStatus(FeeDocument.CostStatus.NOT_CALCULATED);
            // 深挖二十轮：转未计成本须清旧成本额，不呈现陈旧成本
            doc.setCostTotalAmount(null);
            doc.setCostNote(COST_NOT_CALCULATED_NOTE);
            return;
        }
        RebuiltFacts rebuilt = rebuildFacts(doc);
        if (rebuilt == null || rebuilt.facts() == null) {
            doc.setCostStatus(FeeDocument.CostStatus.NOT_CALCULATED);
            doc.setCostTotalAmount(null);
            doc.setCostNote(COST_NOT_CALCULATED_NOTE);
            return;
        }
        Set<FeeItem.Category> categories = switch (doc.getSourceType()) {
            case INBOUND -> Set.of(FeeItem.Category.INBOUND_OPERATION);
            case OUTBOUND -> Set.of(FeeItem.Category.OUTBOUND_OPERATION);
            case RETURN -> Set.of(FeeItem.Category.RETURN_OPERATION);
            case DEFECTIVE_DISPOSAL -> Set.of(FeeItem.Category.RETURN_OPERATION);
            case EXCEPTION_PARCEL -> Set.of(FeeItem.Category.RETURN_OPERATION);
            case RENT -> Set.of();
        };
        BigDecimal costTotal = BigDecimal.ZERO;
        java.util.List<FeeDocumentLine> addedCostLines = new java.util.ArrayList<>();
        for (FeeCalculationService.CalculatedLine line : calculationService
                .calculate(tenantId, payable.plan(), rebuilt.facts(), categories)) {
            FeeDocumentLine costLine = costLine(tenantId, operator, line.feeItemId(),
                    line.feeItemName(), line.qty(), line.unitPrice(), line.amount(), line.calcTrace());
            doc.getLines().add(costLine);
            addedCostLines.add(costLine);
            costTotal = costTotal.add(line.amount());
        }
        // 物流费成本侧重放（WP-09 补齐 WP-08 留项）：仅出库单，应付方案挂载的物流费按同一事实重演
        if (doc.getSourceType() == FeeDocument.SourceType.OUTBOUND && rebuilt.freightFacts() != null) {
            FreightCalculationService.FreightResult freight = freightCalculationService
                    .calculate(tenantId, payable.plan(), rebuilt.freightFacts());
            if (freight.status() == FreightCalculationService.Status.OK) {
                for (FreightCalculationService.CalcLine line : freight.lines()) {
                    doc.getLines().add(costLine(tenantId, operator, null, line.name(), line.qty(), line.unitPrice(),
                            line.amount(), "成本侧物流费重放：" + line.calcTrace()));
                    costTotal = costTotal.add(line.amount());
                }
            } else if (freight.status() == FreightCalculationService.Status.UNZONED
                    || freight.status() == FreightCalculationService.Status.OVERWEIGHT) {
                // 深挖二十三轮：成本侧未定价此前丢行后无条件标 CALCULATED，
                // 利润按缺成本虚高。现撤本次成本行、标未计成本明示状态。
                doc.getLines().removeAll(addedCostLines);
                doc.setCostStatus(FeeDocument.CostStatus.NOT_CALCULATED);
                doc.setCostTotalAmount(null);
                doc.setCostNote("未计成本：应付物流费未定价（" + freight.status()
                        + "），利润口径不可用（修正配置后重新计费）");
                return;
            }
        }
        doc.setCostTotalAmount(costTotal.setScale(4, RoundingMode.HALF_UP));
        doc.setCostStatus(FeeDocument.CostStatus.CALCULATED);
        doc.setCostNote(null);
    }

    private FeeDocumentLine costLine(Long tenantId, String operator, Long feeItemId, String name, int qty,
                                     BigDecimal unitPrice, BigDecimal amount, String trace) {
        FeeDocumentLine docLine = new FeeDocumentLine();
        // 租户/审计在建行时即落齐：费用单先落库后增强，成本行追加后任何查询自动 flush
        // 都会立即插入，不再依赖调用方事后回填（登记小项清理，2026-12-13）。
        docLine.setTenantId(tenantId);
        docLine.setCreatedBy(operator);
        docLine.setUpdatedBy(operator);
        docLine.setSide(FeeDocumentLine.Side.COST);
        docLine.setFeeItemId(feeItemId);
        docLine.setFeeItemName(name);
        docLine.setCalcTrace(trace);
        docLine.setQty(qty);
        docLine.setUnitPrice(unitPrice);
        docLine.setAmount(amount);
        return docLine;
    }

    /** 利润视图（规格 §7.1）：未计成本时 profit 不可用并带标注，禁止伪利润率。 */
    public record ProfitView(BigDecimal revenue, BigDecimal cost, BigDecimal profit,
                             boolean costCalculated, String note) {
    }

    public ProfitView profitOf(FeeDocument doc) {
        BigDecimal revenue = doc.getTotalAmount() == null ? BigDecimal.ZERO : doc.getTotalAmount();
        if (doc.getCostStatus() != FeeDocument.CostStatus.CALCULATED) {
            return new ProfitView(revenue, null, null, false,
                    doc.getCostNote() == null ? COST_NOT_CALCULATED_NOTE : doc.getCostNote());
        }
        BigDecimal cost = doc.getCostTotalAmount() == null ? BigDecimal.ZERO : doc.getCostTotalAmount();
        return new ProfitView(revenue, cost, revenue.subtract(cost), true, null);
    }

    /** 按单据来源重建计费事实（操作费 FeeFacts + 出库物流费 FreightFacts）；公开供重新计费同源复用。 */
    public record RebuiltFacts(FeeFacts facts, FreightFacts freightFacts) {
    }

    public RebuiltFacts rebuildFacts(FeeDocument doc) {
        RebuiltFacts rebuilt = rebuildFactsAtToday(doc);
        if (rebuilt == null || doc.getBusinessDate() == null) {
            return rebuilt;
        }
        // 深挖二十轮：重建事实业务日恒为今天，跨附加费窗口/燃油期重算金额漂移；
        // 以单据业务日覆盖（方案解析本就按业务日，事实须同日）
        return new RebuiltFacts(
                rebuilt.facts() == null ? null : rebuilt.facts().withBusinessDate(doc.getBusinessDate()),
                rebuilt.freightFacts() == null ? null
                        : rebuilt.freightFacts().withBusinessDate(doc.getBusinessDate()));
    }

    private RebuiltFacts rebuildFactsAtToday(FeeDocument doc) {
        Long tenantId = doc.getTenantId();
        return switch (doc.getSourceType()) {
            case INBOUND -> {
                InboundOrder order = inboundOrderRepository.findByTenantIdAndId(tenantId, doc.getSourceId()).orElse(null);
                if (order == null) {
                    yield null;
                }
                // 深挖二十轮：事实重建与生成侧同口径（§142 只修生成侧）——此前不分
                // 主单/补充单按实收全量重建，成本侧重演与重新计费把补收量双收。
                // 补充单（supplementary，sourceRef=补收上架单号）：基数 = 该补收
                // 上架单计划量、箱数 0；找不到对应上架单回 null（未计成本明示，
                // 不拿全单实收冒充）。主单：实收扣全部补收计划量。
                var putaways = putawayOrderRepository
                        .findByTenantIdAndInboundOrderId(tenantId, order.getId());
                if (doc.isSupplementary()) {
                    var topup = putaways.stream()
                            .filter(po -> po.isTopup() && po.getDocNo() != null
                                    && po.getDocNo().equals(doc.getSourceRef()))
                            .findFirst().orElse(null);
                    if (topup == null) {
                        yield null;
                    }
                    var basis = putawayLineRepository
                            .findByTenantIdAndPutawayOrderId(tenantId, topup.getId()).stream()
                            .map(pl -> new InboundFeeCalculator.QtyBasis(
                                    pl.getProductId(), pl.getPlannedQty(), true))
                            .toList();
                    yield new RebuiltFacts(factsFactory.forInbound(tenantId, order, basis), null);
                }
                java.util.Map<Long, Integer> topupByProduct = new java.util.HashMap<>();
                putaways.stream().filter(com.fleexspace.inbound.domain.PutawayOrder::isTopup)
                        .forEach(po -> putawayLineRepository
                                .findByTenantIdAndPutawayOrderId(tenantId, po.getId())
                                .forEach(pl -> topupByProduct.merge(pl.getProductId(),
                                        pl.getPlannedQty(), Integer::sum)));
                var basis = inboundLineRepository
                        .findByTenantIdAndInboundOrderId(tenantId, order.getId()).stream()
                        .map(l -> new InboundFeeCalculator.QtyBasis(l.getProductId(),
                                Math.max(0, l.getReceivedQty()
                                        - topupByProduct.getOrDefault(l.getProductId(), 0))))
                        .toList();
                yield new RebuiltFacts(factsFactory.forInbound(tenantId, order, basis), null);
            }
            case OUTBOUND -> {
                OutboundOrder order = outboundOrderRepository.findByTenantIdAndId(tenantId, doc.getSourceId()).orElse(null);
                if (order == null) {
                    yield null;
                }
                var lines = outboundLineRepository.findByTenantIdAndOutboundOrderId(tenantId, order.getId());
                var parcels = outboundParcelRepository
                        .findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, order.getId());
                var context = new OutboundFeeCalculator.FeeContext(order, lines, parcels, order.getBillingWeightKg());
                yield new RebuiltFacts(factsFactory.forOutbound(tenantId, context),
                        factsFactory.freightFactsForOutbound(tenantId, context));
            }
            case RETURN -> {
                ReturnOrder order = returnOrderRepository.findByTenantIdAndId(tenantId, doc.getSourceId()).orElse(null);
                if (order == null) {
                    yield null;
                }
                yield new RebuiltFacts(factsFactory.forReturn(tenantId, order,
                        returnLineRepository.findByTenantIdAndReturnOrderId(tenantId, order.getId())), null);
            }
            case DEFECTIVE_DISPOSAL -> {
                var disposal = defectiveDisposalRepository.findByTenantIdAndId(tenantId, doc.getSourceId())
                        .orElse(null);
                if (disposal == null) {
                    yield null;
                }
                yield new RebuiltFacts(factsFactory.forDefectiveDisposal(tenantId, disposal), null);
            }
            case EXCEPTION_PARCEL -> {
                var parcel = exceptionParcelRepository.findByTenantIdAndId(tenantId, doc.getSourceId())
                        .orElse(null);
                if (parcel == null || parcel.getDispositionCode() == null) {
                    yield null;
                }
                // 事实按生成时所选状态的计费标识重建：以异常件落库的处置状态代码回查配置集取标识；
                // 状态已无计费标识（事后改配）时事实为空集，成本侧据此不命中（与生成侧口径分开留痕）。
                String billingAction = dispositionStateRepository
                        .findByTenantIdAndCode(tenantId, parcel.getDispositionCode())
                        .map(com.fleexspace.inbound.domain.DispositionState::getBillingAction)
                        .orElse(null);
                if (billingAction == null) {
                    yield null;
                }
                yield new RebuiltFacts(factsFactory.forExceptionParcel(tenantId, parcel, billingAction), null);
            }
            case RENT -> null;
        };
    }
}
