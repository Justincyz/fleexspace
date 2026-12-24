package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.PutawayLineRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 费用单生成（WP-04 范围 = 生成时点 + 单据结构；金额口径见各计算接缝的注释）：
 * 入库主单在上架全部完成时按实收件数生成且只生成一次；补收上架完成生成补充单（与主单分开）；
 * 退件在处理完成时按方案计费项注册表生成，无项即 0 元空单。全部幂等（同源同 ref 不重复生成）。
 */
@Service
public class FeeDocumentService {

    private final FeeDocumentRepository feeDocumentRepository;
    private final PutawayOrderRepository putawayOrderRepository;
    private final PutawayLineRepository putawayLineRepository;
    private final InboundFeeCalculator inboundFeeCalculator;
    private final ReturnFeeItemRegistry returnFeeItemRegistry;
    private final InboundDocNoGenerator docNoGenerator;
    private final org.springframework.beans.factory.ObjectProvider<FeeDocumentEnricher> enrichers;
    private final org.springframework.beans.factory.ObjectProvider<ReturnFeeCalculator> returnFeeCalculator;
    private final org.springframework.beans.factory.ObjectProvider<DisposalFeeCalculator> disposalFeeCalculator;
    private final org.springframework.beans.factory.ObjectProvider<ExceptionParcelFeeCalculator> exceptionParcelFeeCalculator;

    public FeeDocumentService(FeeDocumentRepository feeDocumentRepository,
                              PutawayOrderRepository putawayOrderRepository,
                              PutawayLineRepository putawayLineRepository,
                              InboundFeeCalculator inboundFeeCalculator,
                              ReturnFeeItemRegistry returnFeeItemRegistry,
                              InboundDocNoGenerator docNoGenerator,
                              org.springframework.beans.factory.ObjectProvider<FeeDocumentEnricher> enrichers,
                              org.springframework.beans.factory.ObjectProvider<ReturnFeeCalculator> returnFeeCalculator,
                              org.springframework.beans.factory.ObjectProvider<DisposalFeeCalculator> disposalFeeCalculator,
                              org.springframework.beans.factory.ObjectProvider<ExceptionParcelFeeCalculator> exceptionParcelFeeCalculator) {
        this.feeDocumentRepository = feeDocumentRepository;
        this.putawayOrderRepository = putawayOrderRepository;
        this.putawayLineRepository = putawayLineRepository;
        this.inboundFeeCalculator = inboundFeeCalculator;
        this.returnFeeItemRegistry = returnFeeItemRegistry;
        this.docNoGenerator = docNoGenerator;
        this.enrichers = enrichers;
        this.returnFeeCalculator = returnFeeCalculator;
        this.disposalFeeCalculator = disposalFeeCalculator;
        this.exceptionParcelFeeCalculator = exceptionParcelFeeCalculator;
    }

    /** 入库主费用单：基数 = 各行实收件数（按实收计费，少收不按预报收费——批次 A 修正口径）。 */
    @Transactional
    public FeeDocument generateForInbound(Long tenantId, InboundOrder order, List<InboundLine> lines,
                                          String operator) {
        return feeDocumentRepository
                .findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(tenantId, FeeDocument.SourceType.INBOUND,
                        order.getId(), order.getDocNo())
                .orElseGet(() -> {
                    // 深挖十六轮：补收量已并入行实收，补收在主上架完成前发生时主单基数
                    // 须扣减补收上架计划量，否则补收量在补充单与主单双重计费
                    java.util.Map<Long, Integer> topupByProduct = new java.util.HashMap<>();
                    putawayOrderRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId())
                            .stream().filter(com.fleexspace.inbound.domain.PutawayOrder::isTopup)
                            .forEach(po -> putawayLineRepository
                                    .findByTenantIdAndPutawayOrderId(tenantId, po.getId())
                                    .forEach(pl -> topupByProduct.merge(pl.getProductId(),
                                            pl.getPlannedQty(), Integer::sum)));
                    List<InboundFeeCalculator.QtyBasis> basis = lines.stream()
                            .map(l -> new InboundFeeCalculator.QtyBasis(l.getProductId(),
                                    Math.max(0, l.getReceivedQty()
                                            - topupByProduct.getOrDefault(l.getProductId(), 0))))
                            .toList();
                    List<FeeDocumentLine> docLines = inboundFeeCalculator.calculate(order, basis).stream()
                            .map(this::toLine)
                            .toList();
                    return persist(tenantId, FeeDocument.SourceType.INBOUND, order.getId(), order.getDocNo(),
                            order.getDocNo(), order.getCustomerId(), order.getWarehouseId(), false, docLines,
                            operator);
                });
    }

    /** 补收补充费用单：基数 = 本次补收件数，ref = 补收上架单号，与主单分开成单（TC-WP04-001）。 */
    @Transactional
    public FeeDocument generateForTopup(Long tenantId, InboundOrder order, Long productId, int qty,
                                        String putawayDocNo, String operator) {
        return feeDocumentRepository
                .findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(tenantId, FeeDocument.SourceType.INBOUND,
                        order.getId(), putawayDocNo)
                .orElseGet(() -> {
                    List<FeeDocumentLine> docLines = inboundFeeCalculator.calculate(order,
                                    List.of(new InboundFeeCalculator.QtyBasis(productId, qty, true))).stream()
                            .map(this::toLine)
                            .toList();
                    return persist(tenantId, FeeDocument.SourceType.INBOUND, order.getId(), order.getDocNo(),
                            putawayDocNo, order.getCustomerId(), order.getWarehouseId(), true, docLines, operator);
                });
    }

    /**
     * 退件费用单：严格按方案计费项生成，无项 → 0 元空单，绝不补记（TC-WP04-018）。
     * WP-07 起：装配了 ReturnFeeCalculator（方案驱动）时以其为准；未装配回落注册表口径。
     */
    @Transactional
    public FeeDocument generateForReturn(Long tenantId, ReturnOrder order, String operator) {
        return feeDocumentRepository
                .findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(tenantId, FeeDocument.SourceType.RETURN,
                        order.getId(), order.getDocNo())
                .orElseGet(() -> {
                    ReturnFeeCalculator calculator = returnFeeCalculator.getIfAvailable();
                    if (calculator != null) {
                        List<FeeDocumentLine> docLines = calculator.calculate(order).stream()
                                .map(this::toLine)
                                .toList();
                        return persist(tenantId, FeeDocument.SourceType.RETURN, order.getId(), order.getDocNo(),
                                order.getDocNo(), order.getCustomerId(), order.getWarehouseId(), false, docLines,
                                operator);
                    }
                    List<FeeDocumentLine> docLines = returnFeeItemRegistry
                            .itemsFor(tenantId, order.getCustomerId()).stream()
                            .map(item -> {
                                FeeDocumentLine line = new FeeDocumentLine();
                                line.setTenantId(tenantId);
                                line.setFeeItemName(item.name());
                                line.setQty(1);
                                line.setUnitPrice(item.amount());
                                line.setAmount(item.amount().setScale(4, RoundingMode.HALF_UP));
                                line.setCreatedBy(operator);
                                line.setUpdatedBy(operator);
                                return line;
                            })
                            .toList();
                    return persist(tenantId, FeeDocument.SourceType.RETURN, order.getId(), order.getDocNo(),
                            order.getDocNo(), order.getCustomerId(), order.getWarehouseId(), false, docLines,
                            operator);
                });
    }

    /**
     * 次品弃置费用单（D0010）：弃置执行时生成且只生成一次（幂等键 = 弃置单）；
     * 金额由 DisposalFeeCalculator 接缝（方案驱动，事实含 disposedQty）给出，
     * 未装配或方案未配弃置费用项 → 无行 0 元单，绝不补记。
     */
    @Transactional
    public FeeDocument generateForDefectiveDisposal(Long tenantId,
                                                      com.fleexspace.inbound.domain.DefectiveDisposal disposal,
                                                      String operator) {
        return feeDocumentRepository
                .findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(tenantId,
                        FeeDocument.SourceType.DEFECTIVE_DISPOSAL, disposal.getId(), disposal.getDocNo())
                .orElseGet(() -> {
                    DisposalFeeCalculator calculator = disposalFeeCalculator.getIfAvailable();
                    List<FeeDocumentLine> docLines = calculator == null ? List.of()
                            : calculator.calculate(disposal).stream().map(this::toLine).toList();
                    return persist(tenantId, FeeDocument.SourceType.DEFECTIVE_DISPOSAL, disposal.getId(),
                            disposal.getDocNo(), disposal.getDocNo(), disposal.getCustomerId(),
                            disposal.getWarehouseId(), false, docLines, operator);
                });
    }

    /**
     * 异常件处置费用单（异常件处置数据驱动化包）：异常件以带计费标识的处置状态关闭时生成
     * 且只生成一次（幂等键 = 异常件单）；金额由 ExceptionParcelFeeCalculator 接缝
     * （方案驱动，事实处置量按状态 billingAction 发出）给出，未装配或方案未配对应
     * 费用项 → 无行 0 元单，绝不补记。状态无计费标识或异常件无客户时不生成
     * （调用方守卫，本方法不再判）。
     */
    @Transactional
    public FeeDocument generateForExceptionParcel(Long tenantId,
                                                  com.fleexspace.inbound.domain.ExceptionParcel parcel,
                                                  String billingAction, String operator) {
        return feeDocumentRepository
                .findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(tenantId,
                        FeeDocument.SourceType.EXCEPTION_PARCEL, parcel.getId(), parcel.getDocNo())
                .orElseGet(() -> {
                    ExceptionParcelFeeCalculator calculator = exceptionParcelFeeCalculator.getIfAvailable();
                    List<FeeDocumentLine> docLines = calculator == null ? List.of()
                            : calculator.calculate(parcel, billingAction).stream().map(this::toLine).toList();
                    return persist(tenantId, FeeDocument.SourceType.EXCEPTION_PARCEL, parcel.getId(),
                            parcel.getDocNo(), parcel.getDocNo(), parcel.getCustomerId(),
                            parcel.getWarehouseId(), false, docLines, operator);
                });
    }

    /**
     * 出库费用单（WP-05 接入）：出库完成时生成且只生成一次；金额行由出库侧费用接缝
     * （OutboundFeeCalculator）给出——WP-05 占位实现为空行 0 元单，WP-07/WP-08 替换计算。
     */
    @Transactional
    public FeeDocument generateForOutbound(Long tenantId, Long sourceId, String sourceDocNo,
                                           Long customerId, Long warehouseId,
                                           List<InboundFeeCalculator.FeeLineDraft> drafts, String operator) {
        return feeDocumentRepository
                .findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(tenantId, FeeDocument.SourceType.OUTBOUND,
                        sourceId, sourceDocNo)
                .orElseGet(() -> persist(tenantId, FeeDocument.SourceType.OUTBOUND, sourceId, sourceDocNo,
                        sourceDocNo, customerId, warehouseId, false,
                        drafts.stream().map(this::toLine).toList(), operator));
    }

    private FeeDocumentLine toLine(InboundFeeCalculator.FeeLineDraft draft) {
        FeeDocumentLine line = new FeeDocumentLine();
        line.setFeeItemName(draft.feeItemName());
        line.setFeeItemId(draft.feeItemId());
        line.setCalcTrace(draft.calcTrace());
        line.setQty(draft.qty());
        line.setUnitPrice(draft.unitPrice());
        line.setAmount(draft.amount());
        return line;
    }

    private FeeDocument persist(Long tenantId, FeeDocument.SourceType sourceType, Long sourceId,
                                String sourceDocNo, String sourceRef, Long customerId, Long warehouseId,
                                boolean supplementary, List<FeeDocumentLine> lines, String operator) {
        FeeDocument doc = new FeeDocument();
        doc.setTenantId(tenantId);
        doc.setDocNo(docNoGenerator.feeDocNo(tenantId));
        doc.setSourceType(sourceType);
        doc.setSourceId(sourceId);
        doc.setSourceDocNo(sourceDocNo);
        doc.setSourceRef(sourceRef);
        doc.setCustomerId(customerId);
        doc.setWarehouseId(warehouseId);
        doc.setSupplementary(supplementary);
        doc.setStatus(FeeDocument.Status.UNBILLED);
        for (FeeDocumentLine line : lines) {
            line.setTenantId(tenantId);
            line.setCreatedBy(operator);
            line.setUpdatedBy(operator);
            doc.getLines().add(line);
        }
        doc.setCreatedBy(operator);
        doc.setUpdatedBy(operator);
        // 先落库取 ID 再走增强：增强内含余额过账（FEE_CHARGE 流水 refId 须指向本费用单），
        // 未落库时 doc.getId() 为空会写出 refId 为空的流水（登记小项清理，2026-12-13）。
        doc = feeDocumentRepository.save(doc);
        // WP-07 增强接缝：方案落痕 + 成本侧（应付计价/未计成本标注）；未装配时单据与 WP-04/05 口径一致
        FeeDocument saved = doc;
        enrichers.orderedStream().forEach(e -> e.enrich(saved, operator));
        for (FeeDocumentLine line : doc.getLines()) {
            if (line.getTenantId() == null) {
                line.setTenantId(tenantId);
            }
            if (line.getCreatedBy() == null) {
                line.setCreatedBy(operator);
                line.setUpdatedBy(operator);
            }
        }
        // 应收合计只计 RECEIVABLE 行；成本行另计 costTotalAmount（由 enricher 回填）
        BigDecimal total = doc.getLines().stream()
                .filter(l -> l.getSide() != FeeDocumentLine.Side.COST)
                .map(FeeDocumentLine::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        doc.setTotalAmount(total.setScale(4, RoundingMode.HALF_UP));
        doc.setUpdatedBy(operator);
        return feeDocumentRepository.save(doc);
    }

    // ---------------------------------------------------------------- 查询（WP-10 REST 入口）

    /** 费用单详情：行集合在事务内初始化后返回（open-in-view=false，序列化不得触发懒加载）。 */
    @Transactional(readOnly = true)
    public FeeDocument getDocument(Long tenantId, Long feeDocId) {
        FeeDocument doc = feeDocumentRepository.findByTenantIdAndId(tenantId, feeDocId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "费用单不存在: " + feeDocId));
        doc.getLines().size();
        return doc;
    }

    /** 客户费用单列表（行集合逐单初始化，口径同 getDocument）。 */
    @Transactional(readOnly = true)
    public List<FeeDocument> listForCustomer(Long tenantId, Long customerId) {
        List<FeeDocument> docs = feeDocumentRepository
                .findByTenantIdAndCustomerIdOrderByIdAsc(tenantId, customerId);
        docs.forEach(d -> d.getLines().size());
        return docs;
    }
}
