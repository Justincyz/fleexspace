package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.service.FreightCalculationService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 费用单重新计费（规格 §5.7 / 批次 C、J12 实测，WP-09，TC-WP09-015 / TC-WP07-016）：
 * 未调整、未出账的费用单可按「当前方案」重算——应收行全量替换、成本侧同口径重演；
 * 已过账单据按差额轧差（RECALC_DELTA），未计费单据首次算通则转已计费并全额过账。
 * 失败一律落任务中心记录并写明原因（不抛业务异常）：已手动调整 / 已出账 /
 * 方案缺失或过期——「未找到对应的方案」（批次 J12 原文口径：方案过期后显示仍已审核
 * 但计费取不到方案，本系统方案到期自动 EXPIRED、解析口径一致）。
 */
@Service
public class FeeDocumentRecalculationService {

    private final FeeDocumentRepository feeDocumentRepository;
    private final PricingPlanService planService;
    private final FeeCalculationService calculationService;
    private final FreightCalculationService freightCalculationService;
    private final BillingFeeDocumentEnricher enricher;
    private final BalanceLedgerService ledgerService;
    private final TaskCenterService taskCenterService;
    private final AuditService auditService;
    private final TransactionTemplate txTemplate;

    public FeeDocumentRecalculationService(FeeDocumentRepository feeDocumentRepository,
                                           PricingPlanService planService,
                                           FeeCalculationService calculationService,
                                           FreightCalculationService freightCalculationService,
                                           BillingFeeDocumentEnricher enricher,
                                           BalanceLedgerService ledgerService,
                                           TaskCenterService taskCenterService,
                                           AuditService auditService,
                                           PlatformTransactionManager transactionManager) {
        this.feeDocumentRepository = feeDocumentRepository;
        this.planService = planService;
        this.calculationService = calculationService;
        this.freightCalculationService = freightCalculationService;
        this.enricher = enricher;
        this.ledgerService = ledgerService;
        this.taskCenterService = taskCenterService;
        this.auditService = auditService;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 深挖四十三轮（§149 登记重算意外异常不落任务中心）：此前意外异常整事务
     * 回滚、无任务记录、运营无落点。现外层非事务捕获：内层事务执行重算，
     * 意外异常回滚内层后在新事务落 FAILED 任务记录（与账单导出同口径）；
     * 费用单不存在的 NOT_FOUND 维持抛出（调用方 404 语义不变）。
     */
    public AsyncTask recalculate(Long tenantId, Long feeDocId, String operator) {
        try {
            return txTemplate.execute(status -> recalculateInTx(tenantId, feeDocId, operator));
        } catch (BizException e) {
            if (e.errorCode() == ErrorCode.NOT_FOUND) {
                throw e;
            }
            return recordUnexpectedFailure(tenantId, feeDocId, operator, e);
        } catch (RuntimeException e) {
            return recordUnexpectedFailure(tenantId, feeDocId, operator, e);
        }
    }

    private AsyncTask recordUnexpectedFailure(Long tenantId, Long feeDocId, String operator,
                                              RuntimeException cause) {
        String reason = cause.getClass().getSimpleName()
                + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
        if (reason.length() > 500) {
            reason = reason.substring(0, 500);
        }
        return failed(tenantId, "费用单重新计费 feeDocId=" + feeDocId,
                "重新计费意外失败（原费用单未变更）: " + reason, operator);
    }

    private AsyncTask recalculateInTx(Long tenantId, Long feeDocId, String operator) {
        FeeDocument doc = feeDocumentRepository.findByTenantIdAndIdForUpdate(tenantId, feeDocId) // 深挖十轮：费用单行锁，调整/重算 vs 出账串行化
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "费用单不存在: " + feeDocId));
        String source = "费用单重新计费 " + doc.getDocNo();
        if (doc.getStatus() == FeeDocument.Status.POSTED) {
            return failed(tenantId, source, "费用单已出账，不可重新计费", operator);
        }
        if (doc.isAdjusted()) {
            return failed(tenantId, source, "费用单已手动调整，不可重新计费", operator);
        }
        if (doc.getSourceType() == FeeDocument.SourceType.RENT) {
            return failed(tenantId, source, "仓租单由日结引擎生成，不走重新计费", operator);
        }
        LocalDate businessDate = doc.getBusinessDate();
        PricingPlanService.PlanResolution resolution = planService.resolvePlan(tenantId,
                doc.getCustomerId(), doc.getWarehouseId(), PricingPlan.Type.RECEIVABLE, businessDate);
        if (resolution.kind() != PricingPlanService.ResolutionKind.FOUND) {
            return failed(tenantId, source, "未找到对应的方案", operator);
        }
        BillingFeeDocumentEnricher.RebuiltFacts rebuilt = enricher.rebuildFacts(doc);
        if (rebuilt == null || rebuilt.facts() == null) {
            return failed(tenantId, source, "计费事实重建失败：来源单据不存在", operator);
        }
        PricingPlan plan = resolution.plan();
        Set<FeeItem.Category> categories = switch (doc.getSourceType()) {
            case INBOUND -> Set.of(FeeItem.Category.INBOUND_OPERATION);
            case OUTBOUND -> Set.of(FeeItem.Category.OUTBOUND_OPERATION);
            case RETURN -> Set.of(FeeItem.Category.RETURN_OPERATION);
            case DEFECTIVE_DISPOSAL -> Set.of(FeeItem.Category.RETURN_OPERATION);
            case EXCEPTION_PARCEL -> Set.of(FeeItem.Category.RETURN_OPERATION);
            case RENT -> Set.of();
        };
        List<FeeDocumentLine> newLines = new ArrayList<>();
        for (FeeCalculationService.CalculatedLine line : calculationService
                .calculate(tenantId, plan, rebuilt.facts(), categories)) {
            newLines.add(receivableLine(doc, line.feeItemId(), line.feeItemName(), line.qty(),
                    line.unitPrice(), line.amount(), line.calcTrace(), operator));
        }
        if (doc.getSourceType() == FeeDocument.SourceType.OUTBOUND && rebuilt.freightFacts() != null) {
            FreightCalculationService.FreightResult freight = freightCalculationService
                    .calculate(tenantId, plan, rebuilt.freightFacts());
            // 深挖十八轮：重算时点配置已变，UNZONED/OVERWEIGHT 此前静默丢物流费行
            // 并报 SUCCESS 差额全额退回。NO_FREIGHT（方案未挂该渠道）为正常不计，
            // 其余非 OK 任务失败明示、不改单据不轧差。
            if (freight.status() == FreightCalculationService.Status.UNZONED
                    || freight.status() == FreightCalculationService.Status.OVERWEIGHT) {
                return failed(tenantId, source,
                        "物流费重算失败（" + freight.status() + "），原费用单未变更", operator);
            }
            if (freight.status() == FreightCalculationService.Status.OK) {
                for (FreightCalculationService.CalcLine line : freight.lines()) {
                    newLines.add(receivableLine(doc, null, line.name(), line.qty(), line.unitPrice(),
                            line.amount(), line.calcTrace(), operator));
                }
            }
        }
        BigDecimal oldSettlement = doc.getSettlementAmount() == null ? BigDecimal.ZERO : doc.getSettlementAmount();
        String oldCurrency = doc.getCurrency();
        boolean wasBilled = doc.getStatus() == FeeDocument.Status.BILLED;
        BigDecimal newSettlement = newLines.stream().map(FeeDocumentLine::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(4, RoundingMode.HALF_UP);
        doc.getLines().clear();
        doc.getLines().addAll(newLines);
        doc.setPlanId(plan.getId());
        doc.setCurrency(plan.getCurrency());
        doc.setSettlementAmount(newSettlement);
        doc.setTotalAmount(newSettlement);
        doc.setStatus(FeeDocument.Status.BILLED);
        enricher.enrichCostSide(doc, operator);
        doc.setUpdatedBy(operator);
        doc = feeDocumentRepository.save(doc);
        if (wasBilled) {
            // 深挖十八轮：换币种重算此前只以新币种轧差额，旧币种已扣永不冲回。
            // 币种变化时旧币种全额冲回 + 新币种全额扣；同币种维持差额轧差。
            if (oldCurrency != null && !oldCurrency.equalsIgnoreCase(doc.getCurrency())) {
                if (oldSettlement.signum() != 0) {
                    ledgerService.post(tenantId, doc.getCustomerId(), oldCurrency,
                            BalanceFlow.Type.RECALC_DELTA, oldSettlement, "FEE_DOCUMENT", doc.getId(),
                            doc.getDocNo(), "重新计费换币种：旧币种冲回（" + oldCurrency + " "
                                    + oldSettlement.toPlainString() + "）", operator);
                }
                if (newSettlement.signum() != 0) {
                    ledgerService.post(tenantId, doc.getCustomerId(), doc.getCurrency(),
                            BalanceFlow.Type.RECALC_DELTA, newSettlement.negate(), "FEE_DOCUMENT",
                            doc.getId(), doc.getDocNo(), "重新计费换币种：新币种扣款（"
                                    + doc.getCurrency() + " " + newSettlement.toPlainString() + "）",
                            operator);
                }
            } else {
                BigDecimal delta = newSettlement.subtract(oldSettlement);
                if (delta.signum() != 0) {
                    ledgerService.post(tenantId, doc.getCustomerId(), doc.getCurrency(),
                            BalanceFlow.Type.RECALC_DELTA, delta.negate(), "FEE_DOCUMENT", doc.getId(),
                            doc.getDocNo(), "重新计费差额轧差（" + oldSettlement.toPlainString()
                                    + " → " + newSettlement.toPlainString() + "）", operator);
                }
            }
        } else {
            ledgerService.postFeeCharge(tenantId, doc, operator);
        }
        // 深挖十八轮审计完整性：重算改结算额+轧差过账此前只有任务中心记录
        auditService.record(tenantId, "EMPLOYEE", operator, "FEE_DOCUMENT_RECALCULATED",
                "FEE_DOCUMENT", doc.getDocNo(),
                "重新计费 " + (oldCurrency == null ? "" : oldCurrency + " ")
                        + oldSettlement.toPlainString() + " → " + doc.getCurrency() + " "
                        + newSettlement.toPlainString());
        return taskCenterService.record(tenantId, AsyncTask.Type.RECALCULATION, AsyncTask.Status.SUCCESS,
                source, 1, 1, 0, null, null, null, operator);
    }

    private AsyncTask failed(Long tenantId, String source, String reason, String operator) {
        return taskCenterService.record(tenantId, AsyncTask.Type.RECALCULATION, AsyncTask.Status.FAILED,
                source, 1, 0, 1, reason, null, null, operator);
    }

    private FeeDocumentLine receivableLine(FeeDocument doc, Long feeItemId, String name, int qty,
                                           BigDecimal unitPrice, BigDecimal amount, String trace, String operator) {
        FeeDocumentLine line = new FeeDocumentLine();
        line.setTenantId(doc.getTenantId());
        line.setSide(FeeDocumentLine.Side.RECEIVABLE);
        line.setFeeItemId(feeItemId);
        line.setFeeItemName(name);
        line.setQty(qty);
        line.setUnitPrice(unitPrice);
        line.setAmount(amount);
        line.setCalcTrace(trace);
        line.setCreatedBy(operator);
        line.setUpdatedBy(operator);
        return line;
    }
}
