package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundBox;
import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayLine;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.repo.InboundBoxRepository;
import com.fleexspace.inbound.repo.InboundDiscrepancyRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.PutawayLineRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.service.WarehouseService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 入库单生命周期与收货（规格 §5.2 / §4.3）：
 * 预报（草稿→待审核→待入库）→ 收货登记（实收/少收/多收）→ 收货完成（落差异 + 生成上架单）→ 上架（PutawayService）。
 * 修正口径：少收必须落差异记录 + 补收队列（批次 A）；超收受 WMS 开关 + 二次确认双闸（TC-WP04-002）；
 * 新品未维护卡收货（TC-WP04-007）；取消仅限未进入作业的状态且对库存零影响（TC-WP04-004）。
 */
@Service
public class InboundService {

    public record LineSpec(Long productId, int forecastQty) {
    }

    public record CreateInboundCommand(Long customerId, Long warehouseId, InboundOrder.ArrivalType arrivalType,
                                       String trackingNo, Long stagingLocationId, List<LineSpec> lines,
                                       InboundOrder.LoadingType loadingType,
                                       java.time.LocalDate expectedArrivalDate) {

        /** 兼容既有六参调用（装柜方式/预计到达未录入 = null）：两字段均可空、无默认口径（见 createOrder）。 */
        public CreateInboundCommand(Long customerId, Long warehouseId, InboundOrder.ArrivalType arrivalType,
                                    String trackingNo, Long stagingLocationId, List<LineSpec> lines) {
            this(customerId, warehouseId, arrivalType, trackingNo, stagingLocationId, lines, null, null);
        }

        /** 兼容既有七参调用（预计到达未录入 = null，盘点 B11/A25）。 */
        public CreateInboundCommand(Long customerId, Long warehouseId, InboundOrder.ArrivalType arrivalType,
                                    String trackingNo, Long stagingLocationId, List<LineSpec> lines,
                                    InboundOrder.LoadingType loadingType) {
            this(customerId, warehouseId, arrivalType, trackingNo, stagingLocationId, lines, loadingType, null);
        }
    }

    public record ReceiveLine(Long lineId, int qty) {
    }

    public record ReceiveCommand(Long orderId, List<ReceiveLine> lines, boolean confirmOverReceipt) {
    }

    private static final Map<InboundOrder.Status, String> STATUS_LABEL = new EnumMap<>(InboundOrder.Status.class);

    static {
        STATUS_LABEL.put(InboundOrder.Status.DRAFT, "新建");
        STATUS_LABEL.put(InboundOrder.Status.PENDING_REVIEW, "待审核");
        STATUS_LABEL.put(InboundOrder.Status.REJECTED, "已驳回");
        STATUS_LABEL.put(InboundOrder.Status.SUBMITTED, "待入库");
        STATUS_LABEL.put(InboundOrder.Status.RECEIVING, "收货中");
        STATUS_LABEL.put(InboundOrder.Status.RECEIVED, "已收货");
        STATUS_LABEL.put(InboundOrder.Status.PUTAWAY_IN_PROGRESS, "上架中");
        STATUS_LABEL.put(InboundOrder.Status.COMPLETED, "已完成");
        STATUS_LABEL.put(InboundOrder.Status.CANCELLING, "取消中");
        STATUS_LABEL.put(InboundOrder.Status.CANCELLED, "已取消");
    }

    private final InboundOrderRepository orderRepository;
    private final InboundLineRepository lineRepository;
    private final InboundBoxRepository boxRepository;
    private final InboundDiscrepancyRepository discrepancyRepository;
    private final PutawayOrderRepository putawayOrderRepository;
    private final PutawayLineRepository putawayLineRepository;
    private final ProductRepository productRepository;
    private final WarehouseService warehouseService;
    private final InboundSettingsService settingsService;
    private final InboundDocNoGenerator docNoGenerator;
    private final BlockedReasonRecorder blockedReasonRecorder;
    /** 前置计费接缝（WP-09）：装配计费域且对客户生效时，费用单在收货完成时点提前生成。 */
    private final org.springframework.beans.factory.ObjectProvider<InboundPreChargePolicy> preChargePolicy;
    private final FeeDocumentService feeDocumentService;
    private final com.fleexspace.platform.service.WarningEvaluationService warningEvaluationService;
    private final com.fleexspace.platform.service.OmsAccountService omsAccountService;

    public InboundService(InboundOrderRepository orderRepository, InboundLineRepository lineRepository,
                          InboundBoxRepository boxRepository, InboundDiscrepancyRepository discrepancyRepository,
                          PutawayOrderRepository putawayOrderRepository, PutawayLineRepository putawayLineRepository,
                          ProductRepository productRepository, WarehouseService warehouseService,
                          InboundSettingsService settingsService,
                          InboundDocNoGenerator docNoGenerator, BlockedReasonRecorder blockedReasonRecorder,
                          org.springframework.beans.factory.ObjectProvider<InboundPreChargePolicy> preChargePolicy,
                          FeeDocumentService feeDocumentService,
                          com.fleexspace.platform.service.WarningEvaluationService warningEvaluationService,
                          com.fleexspace.platform.service.OmsAccountService omsAccountService) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.boxRepository = boxRepository;
        this.discrepancyRepository = discrepancyRepository;
        this.putawayOrderRepository = putawayOrderRepository;
        this.putawayLineRepository = putawayLineRepository;
        this.productRepository = productRepository;
        this.warehouseService = warehouseService;
        this.settingsService = settingsService;
        this.docNoGenerator = docNoGenerator;
        this.blockedReasonRecorder = blockedReasonRecorder;
        this.preChargePolicy = preChargePolicy;
        this.feeDocumentService = feeDocumentService;
        this.warningEvaluationService = warningEvaluationService;
        this.omsAccountService = omsAccountService;
    }

    // ---------------------------------------------------------------- 生命周期

    @Transactional
    public InboundOrder createOrder(Long tenantId, CreateInboundCommand cmd, String operator) {
        // 停用仓服务端守卫（TC-WP02-001 服务端腿）：仓库不存在 404 / 已停用 WAREHOUSE_DISABLED，
        // 不许只靠前端下拉过滤（B9 探针实测停用仓曾可建单）。
        warehouseService.assertWarehouseEnabled(tenantId, cmd.warehouseId());
        if (cmd.lines() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "入库单行不能为空");
        }
        InboundOrder order = new InboundOrder();
        order.setTenantId(tenantId);
        order.setDocNo(docNoGenerator.docNo(tenantId, "INBOUND", "IB"));
        order.setCustomerId(cmd.customerId());
        order.setWarehouseId(cmd.warehouseId());
        // D-20-01：契约 arrivalType 可空（nullable），省略时服务层设默认——既有缺省到仓方式
        // CARTON（纸箱到仓）：联调种子常规建单（DevSeedRunner）与历轮实测造数均以 CARTON 为
        // 常规到仓口径；整柜/快递小包等专用途须显式传。
        order.setArrivalType(cmd.arrivalType() != null ? cmd.arrivalType()
                : InboundOrder.ArrivalType.CARTON);
        // 装柜方式（TC-WP07-011 装柜方式触发腿）：与 arrivalType 不同——本字段可空且无缺省值，
        // 省略 = 未录入（null 落库）：装柜方式只对整柜有意义，散货/快递单据强行落默认值会
        // 伪造条件事实、让整柜卸货费的 LOADING_TYPE 条件假命中；费用项条件按 null 不命中处理。
        order.setLoadingType(cmd.loadingType());
        order.setTrackingNo(cmd.trackingNo());
        // 预计到达日期（盘点 B11/A25）：申报值原样落库，省略 = null 不伪造。
        order.setExpectedArrivalDate(cmd.expectedArrivalDate());
        order.setStagingLocationId(cmd.stagingLocationId());
        order.setStatus(InboundOrder.Status.DRAFT);
        order.setCreatedBy(operator);
        order.setUpdatedBy(operator);
        order = orderRepository.save(order);
        for (LineSpec spec : cmd.lines()) {
            if (spec.forecastQty() <= 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "预报数量必须为正: " + spec.forecastQty());
            }
            Product product = product(tenantId, spec.productId());
            if (!product.getCustomerId().equals(cmd.customerId())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "产品 " + product.getSku() + " 不属于该客户");
            }
            InboundLine line = new InboundLine();
            line.setTenantId(tenantId);
            line.setInboundOrderId(order.getId());
            line.setProductId(spec.productId());
            line.setForecastQty(spec.forecastQty());
            line.setCreatedBy(operator);
            line.setUpdatedBy(operator);
            lineRepository.save(line);
        }
        return order;
    }

    @Transactional
    public InboundOrder submit(Long tenantId, Long orderId, String operator) {
        InboundOrder order = order(tenantId, orderId);
        if (order.getStatus() != InboundOrder.Status.DRAFT && order.getStatus() != InboundOrder.Status.REJECTED) {
            throw illegal(order, "提交");
        }
        order.setStatus(InboundOrder.Status.PENDING_REVIEW);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    @Transactional
    public InboundOrder approve(Long tenantId, Long orderId, String operator) {
        InboundOrder order = order(tenantId, orderId);
        if (order.getStatus() != InboundOrder.Status.PENDING_REVIEW) {
            throw illegal(order, "审核");
        }
        order.setStatus(InboundOrder.Status.SUBMITTED);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    @Transactional
    public InboundOrder reject(Long tenantId, Long orderId, String operator) {
        InboundOrder order = order(tenantId, orderId);
        if (order.getStatus() != InboundOrder.Status.PENDING_REVIEW) {
            throw illegal(order, "驳回");
        }
        order.setStatus(InboundOrder.Status.REJECTED);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    /**
     * 取消（TC-WP04-004）：仅新建/待审核/驳回/待入库可取消；收货中起不可取消（货已在仓作业，
     * 须走异常路径而非取消）。取消为两段式：CANCELLING → completeCancel → CANCELLED；全程零库存影响。
     */
    @Transactional
    public InboundOrder cancel(Long tenantId, Long orderId, String operator) {
        InboundOrder order = order(tenantId, orderId);
        switch (order.getStatus()) {
            case DRAFT, PENDING_REVIEW, REJECTED, SUBMITTED -> {
                order.setStatus(InboundOrder.Status.CANCELLING);
                order.setUpdatedBy(operator);
                return orderRepository.save(order);
            }
            default -> throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "入库单处于「" + STATUS_LABEL.get(order.getStatus()) + "」状态，不可取消");
        }
    }

    /**
     * OMS 提交（深挖三轮 id 型端点归属）：账号定归属客户，他客户单据按不存在
     * 处理（404，不泄露存在性，同 OMS 详情口径）；状态流转沿 {@link #submit}。
     */
    @Transactional
    public InboundOrder submitForCustomer(Long tenantId, String account, Long orderId) {
        requireOwnedByAccount(tenantId, account, orderId);
        return submit(tenantId, orderId, account);
    }

    /** OMS 取消（深挖三轮 id 型端点归属）：口径同 {@link #submitForCustomer}。 */
    @Transactional
    public InboundOrder cancelForCustomer(Long tenantId, String account, Long orderId) {
        requireOwnedByAccount(tenantId, account, orderId);
        return cancel(tenantId, orderId, account);
    }

    private void requireOwnedByAccount(Long tenantId, String account, Long orderId) {
        var acc = omsAccountService.getAccount(tenantId, account);
        orderRepository.findByTenantIdAndId(tenantId, orderId)
                .filter(o -> o.getCustomerId().equals(acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + orderId));
    }

    @Transactional
    public InboundOrder completeCancel(Long tenantId, Long orderId, String operator) {
        InboundOrder order = order(tenantId, orderId);
        if (order.getStatus() != InboundOrder.Status.CANCELLING) {
            throw illegal(order, "完成取消");
        }
        order.setStatus(InboundOrder.Status.CANCELLED);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    // ---------------------------------------------------------------- 收货

    @Transactional
    public InboundOrder receive(Long tenantId, ReceiveCommand cmd, String operator) {
        // 深挖十五轮：空收货拒绝——空 lines 此前也推进 RECEIVING，完成收货生成零行上架单整单卡死成孤儿
        if (cmd.lines() == null || cmd.lines().isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "收货行不能为空");
        }
        // 深挖十轮：先只读过新品门（独立事务留痕更新单行），再行锁串行化收货并复检
        InboundOrder probe = orderPlain(tenantId, cmd.orderId());
        requireReceivable(probe);
        List<InboundLine> probeLines = lineRepository.findByTenantIdAndInboundOrderId(tenantId, probe.getId());
        for (ReceiveLine rl : cmd.lines()) {
            InboundLine line = probeLines.stream().filter(l -> l.getId().equals(rl.lineId())).findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单行不存在: " + rl.lineId()));
            if (rl.qty() <= 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "收货数量必须为正: " + rl.qty());
            }
            checkNewProductGate(probe, line.getProductId(), operator);
        }
        InboundOrder order = order(tenantId, cmd.orderId());
        requireReceivable(order);
        List<InboundLine> lines = lineRepository.findByTenantIdAndInboundOrderIdLocked(tenantId, order.getId());
        // 深挖十五轮：同请求同行重复条目累计校验——逐条用原始 receivedQty 校验可绕过超收双闸
        java.util.Map<Long, Integer> pendingByLine = new java.util.HashMap<>();
        for (ReceiveLine rl : cmd.lines()) {
            InboundLine line = lines.stream().filter(l -> l.getId().equals(rl.lineId())).findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单行不存在: " + rl.lineId()));
            int cumulative = pendingByLine.merge(rl.lineId(), rl.qty(), Integer::sum);
            checkOverReceipt(order, line, cumulative, cmd.confirmOverReceipt());
        }
        for (ReceiveLine rl : cmd.lines()) {
            InboundLine line = lines.stream().filter(l -> l.getId().equals(rl.lineId())).findFirst().orElseThrow();
            line.setReceivedQty(line.getReceivedQty() + rl.qty());
            line.setUpdatedBy(operator);
            lineRepository.save(line);
        }
        order.setStatus(InboundOrder.Status.RECEIVING);
        order.setBlockedReason(null);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    /** 散件分箱收货（每箱一件数口径，箱不以箱库存形态上架）。 */
    @Transactional
    public InboundBox receiveBox(Long tenantId, Long orderId, String boxMarkNo, Long productId, int qty,
                                 boolean confirmOverReceipt, String operator) {
        return receiveBox(tenantId, orderId, boxMarkNo, productId, qty, confirmOverReceipt, boxMarkNo, false,
                operator);
    }

    /** 分箱收货全形态：asBox=true 时整箱以箱库存形态上架（boxBarcode 为客户箱条码）。 */
    @Transactional
    public InboundBox receiveBox(Long tenantId, Long orderId, String boxMarkNo, Long productId, int qtyPerBox,
                                 boolean confirmOverReceipt, String boxBarcode, boolean asBox, String operator) {
        // 深挖十轮：先只读过新品门（独立事务留痕更新单行），再行锁串行化收货并复检
        InboundOrder probe = orderPlain(tenantId, orderId);
        requireReceivable(probe);
        if (qtyPerBox <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "箱内件数必须为正: " + qtyPerBox);
        }
        lineRepository.findByTenantIdAndInboundOrderId(tenantId, orderId).stream()
                .filter(l -> l.getProductId().equals(productId)).findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "该产品不在入库单预报行内"));
        checkNewProductGate(probe, productId, operator);
        InboundOrder order = order(tenantId, orderId);
        requireReceivable(order);
        InboundLine line = lineRepository.findByTenantIdAndInboundOrderIdLocked(tenantId, orderId).stream()
                .filter(l -> l.getProductId().equals(productId)).findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "该产品不在入库单预报行内"));
        // 深挖十六轮：箱唛幂等——同单同箱唛同参数重复提交（双击/重试/双扫）返回既有
        // 箱行不增实收；同箱唛参数不一致明示冲突。已持单行锁，并发双提交串行化。
        for (InboundBox existing : boxRepository.findByTenantIdAndInboundOrderId(tenantId, orderId)) {
            if (existing.getBoxMarkNo() != null && existing.getBoxMarkNo().equals(boxMarkNo)) {
                boolean sameParams = existing.getProductId().equals(productId)
                        && existing.getQty() == qtyPerBox && existing.isAsBox() == asBox
                        && java.util.Objects.equals(existing.getBoxBarcode(), boxBarcode);
                if (!sameParams) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "箱唛 " + boxMarkNo + " 已在本单收货且参数不一致，不可重复收货");
                }
                return existing;
            }
        }
        checkOverReceipt(order, line, qtyPerBox, confirmOverReceipt);
        InboundBox box = new InboundBox();
        box.setTenantId(tenantId);
        box.setInboundOrderId(orderId);
        box.setBoxMarkNo(boxMarkNo);
        box.setBoxBarcode(boxBarcode);
        box.setProductId(productId);
        box.setQty(qtyPerBox);
        box.setAsBox(asBox);
        box.setCreatedBy(operator);
        box.setUpdatedBy(operator);
        box = boxRepository.save(box);
        line.setReceivedQty(line.getReceivedQty() + qtyPerBox);
        line.setUpdatedBy(operator);
        lineRepository.save(line);
        order.setStatus(InboundOrder.Status.RECEIVING);
        order.setBlockedReason(null);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        return box;
    }

    /**
     * 收货完成：逐行对账——实收 ≠ 预报即落差异记录（少收进补收队列、超收留痕），单据标记 hasAbnormal；
     * 生成上架单（分箱则每箱一张，否则整单一张），状态转 RECEIVED。
     */
    @Transactional
    public InboundOrder finishReceiving(Long tenantId, Long orderId, String operator) {
        InboundOrder order = order(tenantId, orderId);
        if (order.getStatus() != InboundOrder.Status.RECEIVING) {
            throw illegal(order, "完成收货");
        }
        List<InboundLine> lines = lineRepository.findByTenantIdAndInboundOrderId(tenantId, orderId);
        boolean abnormal = false;
        for (InboundLine line : lines) {
            if (line.getReceivedQty() != line.getForecastQty()) {
                InboundDiscrepancy d = new InboundDiscrepancy();
                d.setTenantId(tenantId);
                d.setInboundOrderId(orderId);
                d.setInboundLineId(line.getId());
                d.setCustomerId(order.getCustomerId());
                d.setWarehouseId(order.getWarehouseId());
                boolean shortage = line.getReceivedQty() < line.getForecastQty();
                d.setType(shortage ? InboundDiscrepancy.Type.SHORTAGE : InboundDiscrepancy.Type.OVERAGE);
                d.setForecastQty(line.getForecastQty());
                d.setReceivedQty(line.getReceivedQty());
                d.setDiffQty(Math.abs(line.getForecastQty() - line.getReceivedQty()));
                d.setStatus(InboundDiscrepancy.Status.PENDING_CONFIRM);
                d.setCreatedBy(operator);
                d.setUpdatedBy(operator);
                discrepancyRepository.save(d);
                abnormal = true;
                // 预警即时评估（P0009）：差异落记录即评估「入库差异异常」——同单多行差异
                // 由评估侧去重键（规则 × 单据 × 条件）收敛为每规则一条未处理消息。
                warningEvaluationService.evaluate(tenantId,
                        new com.fleexspace.platform.service.WarningEvaluationService.Fact(
                                com.fleexspace.platform.domain.WarningCondition.INBOUND_DISCREPANCY,
                                order.getDocNo(), "INBOUND_ORDER", order.getWarehouseId(), order.getCustomerId(),
                                com.fleexspace.platform.service.WarningEvaluationService.JobTimestamps
                                        .received(java.time.Instant.now())),
                        operator);
            }
        }
        order.setHasAbnormal(abnormal);
        List<InboundBox> boxes = boxRepository.findByTenantIdAndInboundOrderId(tenantId, orderId);
        if (!boxes.isEmpty()) {
            for (InboundBox box : boxes) {
                PutawayOrder po = newPutawayOrder(tenantId, order, box.getId(), false, operator);
                newPutawayLine(tenantId, po.getId(), box.getProductId(), box.getQty(), box.isAsBox(),
                        box.isAsBox() ? box.getQty() : null, box.getBoxBarcode(), operator);
                box.setPutawayOrderId(po.getId());
                box.setUpdatedBy(operator);
                boxRepository.save(box);
            }
            // 深挖十五轮：散件+分箱混收时散件量（实收 − 箱量）另生成上架单，
            // 此前只要有箱就只按箱生成，散件永不上架、无落点且完成後从在途消失
            java.util.Map<Long, Integer> boxedByProduct = new java.util.HashMap<>();
            for (InboundBox box : boxes) {
                boxedByProduct.merge(box.getProductId(), box.getQty(), Integer::sum);
            }
            java.util.Map<Long, Integer> scatterByProduct = new java.util.LinkedHashMap<>();
            for (InboundLine line : lines) {
                int scatter = line.getReceivedQty() - boxedByProduct.getOrDefault(line.getProductId(), 0);
                if (scatter > 0) {
                    scatterByProduct.merge(line.getProductId(), scatter, Integer::sum);
                    boxedByProduct.put(line.getProductId(), line.getReceivedQty());
                }
            }
            if (!scatterByProduct.isEmpty()) {
                PutawayOrder po = newPutawayOrder(tenantId, order, null, false, operator);
                scatterByProduct.forEach((productId, qty) ->
                        newPutawayLine(tenantId, po.getId(), productId, qty, false, null, null, operator));
            }
        } else {
            PutawayOrder po = newPutawayOrder(tenantId, order, null, false, operator);
            for (InboundLine line : lines) {
                if (line.getReceivedQty() > 0) {
                    newPutawayLine(tenantId, po.getId(), line.getProductId(), line.getReceivedQty(), false, null,
                            null, operator);
                }
            }
        }
        order.setStatus(InboundOrder.Status.RECEIVED);
        order.setUpdatedBy(operator);
        order = orderRepository.save(order);
        // 前置计费执行编排（TC-WP07-025 执行侧）：对生效客户，入库费用单在此「收货完成」时点
        // 提前生成并计费（预扣）——与上架完成时点走同一生成方法（按实收件数、幂等），
        // 上架完成时 PutawayService 的再次生成只会命中既有单据、不重单不重扣；
        // 若收货后数量再变（补收另走补充单口径），差额经补充单/重新计费轧差，不在此回改。
        InboundPreChargePolicy policy = preChargePolicy.getIfAvailable();
        if (policy != null && policy.preChargeApplies(tenantId, order.getCustomerId())) {
            feeDocumentService.generateForInbound(tenantId, order, lines, operator);
        }
        return order;
    }

    // ---------------------------------------------------------------- 差异与补收

    @Transactional(readOnly = true)
    public List<InboundDiscrepancy> listDiscrepancies(Long tenantId, Long orderId) {
        return discrepancyRepository.findByTenantIdAndInboundOrderId(tenantId, orderId);
    }

    /** 客户可见差异清单（OMS 侧同源数据，含少收待确认项）。 */
    @Transactional(readOnly = true)
    public List<InboundDiscrepancy> listCustomerDiscrepancies(Long tenantId, Long customerId) {
        return discrepancyRepository.findByTenantIdAndCustomerId(tenantId, customerId);
    }

    /** 补收队列：少收且未闭环（待确认/已确认待补收）的差异——仓库待办 + 客户可见，双队列同源。 */
    @Transactional(readOnly = true)
    public List<InboundDiscrepancy> listTopupQueue(Long tenantId, Long customerId) {
        return discrepancyRepository.findByTenantIdAndCustomerIdAndTypeAndStatusIn(tenantId, customerId,
                InboundDiscrepancy.Type.SHORTAGE,
                List.of(InboundDiscrepancy.Status.PENDING_CONFIRM, InboundDiscrepancy.Status.CONFIRMED));
    }

    @Transactional
    public InboundDiscrepancy confirmDiscrepancy(Long tenantId, Long discrepancyId, String operator) {
        InboundDiscrepancy d = discrepancyRepository.findByTenantIdAndIdLocked(tenantId, discrepancyId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "差异记录不存在: " + discrepancyId));
        if (d.getStatus() != InboundDiscrepancy.Status.PENDING_CONFIRM) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "差异记录已处理，不可重复确认");
        }
        d.setStatus(InboundDiscrepancy.Status.CONFIRMED);
        d.setUpdatedBy(operator);
        return discrepancyRepository.save(d);
    }

    /**
     * 差异客户确认（OMS 面，契约 OMS v1.0.14 新增）：确认语义与状态流转沿
     * {@link #confirmDiscrepancy} 既有口径（PENDING_CONFIRM → CONFIRMED、重复确认
     * 回 ILLEGAL_STATE_TRANSITION 原文），本方法只加客户范围守卫——账号定归属客户
     * （OmsAccountService.getAccount，账号不存在抛 ACCOUNT_NOT_FOUND）；差异不存在、
     * 或差异属他人客户，一律按不存在处理（NOT_FOUND，不泄露存在性，与 OMS 入库
     * 详情的客户维度口径一致）。
     */
    @Transactional
    public InboundDiscrepancy confirmDiscrepancyForCustomer(Long tenantId, String account,
                                                             Long discrepancyId, String operator) {
        var acc = omsAccountService.getAccount(tenantId, account);
        discrepancyRepository.findByTenantIdAndId(tenantId, discrepancyId)
                .filter(d -> d.getCustomerId().equals(acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "差异记录不存在: " + discrepancyId));
        return confirmDiscrepancy(tenantId, discrepancyId, operator);
    }

    /**
     * 补收（TC-WP04-001）：少收差异未闭环时可按差额补收，生成补收上架单；
     * 补收上架完成后差异转 TOPUP_RECEIVED、队列出清，补充费用单由 PutawayService 在上架完成时生成。
     */
    @Transactional
    public PutawayOrder receiveTopup(Long tenantId, Long orderId, Long lineId, int qty, String operator) {
        InboundOrder order = order(tenantId, orderId);
        if (order.getStatus() == InboundOrder.Status.CANCELLING
                || order.getStatus() == InboundOrder.Status.CANCELLED) {
            throw illegal(order, "补收");
        }
        if (qty <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "补收数量必须为正: " + qty);
        }
        InboundLine line = lineRepository.findByTenantIdAndId(tenantId, lineId)
                .filter(l -> l.getInboundOrderId().equals(orderId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单行不存在: " + lineId));
        InboundDiscrepancy shortage = discrepancyRepository.findByTenantIdAndInboundOrderId(tenantId, orderId)
                .stream()
                .filter(d -> d.getInboundLineId().equals(lineId)
                        && d.getType() == InboundDiscrepancy.Type.SHORTAGE
                        && d.getStatus() != InboundDiscrepancy.Status.TOPUP_RECEIVED)
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "该行无未闭环的少收差异，不可补收"));
        if (line.getReceivedQty() + qty > line.getForecastQty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "补收数量超过少收差额: 差额 " + (line.getForecastQty() - line.getReceivedQty()));
        }
        line.setReceivedQty(line.getReceivedQty() + qty);
        line.setUpdatedBy(operator);
        lineRepository.save(line);
        // 补收实收达预报即闭环差异（TC-WP04-001：补收 2 件到仓后差异关闭、队列出清）；
        // 补充费用单的生成时点仍在补收上架完成（见 PutawayService）。
        if (line.getReceivedQty() == line.getForecastQty()) {
            shortage.setReceivedQty(line.getReceivedQty());
            shortage.setStatus(InboundDiscrepancy.Status.TOPUP_RECEIVED);
            shortage.setUpdatedBy(operator);
            discrepancyRepository.save(shortage);
        }
        PutawayOrder po = newPutawayOrder(tenantId, order, null, true, operator);
        newPutawayLine(tenantId, po.getId(), line.getProductId(), qty, false, null, null, operator);
        return po;
    }

    // ---------------------------------------------------------------- 内部

    private void requireReceivable(InboundOrder order) {
        if (order.getStatus() != InboundOrder.Status.SUBMITTED
                && order.getStatus() != InboundOrder.Status.RECEIVING) {
            throw illegal(order, "收货");
        }
    }

    /** 新品门（TC-WP04-007）：产品未完成新品维护 → 收货拦截，单据留阻塞原因，产品进维护队列。 */
    private void checkNewProductGate(InboundOrder order, Long productId, String operator) {
        Product product = product(order.getTenantId(), productId);
        if (product.isNewPending()) {
            String reason = "产品 " + product.getSku() + " 未完成新品维护，收货阻塞（待 WMS 新品维护）";
            // 留痕走独立事务：本异常会回滚收货事务，同事务写痕会一起消失
            blockedReasonRecorder.record(order.getTenantId(), order.getId(), reason, operator);
            throw new BizException(ErrorCode.NEW_PRODUCT_MAINTENANCE_REQUIRED, reason);
        }
    }

    /** 超收双闸（TC-WP04-002）：仓库开关关闭 → 校验失败；开启但未二次确认 → 须确认异常。 */
    private void checkOverReceipt(InboundOrder order, InboundLine line, int addQty, boolean confirmOverReceipt) {
        if (line.getReceivedQty() + addQty > line.getForecastQty()) {
            if (!settingsService.isOverReceiptAllowed(order.getTenantId(), order.getWarehouseId())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "实收将超过预报数量，且本仓未开启超收（WMS 设置），收货被拒绝");
            }
            if (!confirmOverReceipt) {
                throw new BizException(ErrorCode.OVER_RECEIPT_CONFIRMATION_REQUIRED,
                        "实收将超过预报数量，须收货员二次确认后方可超收");
            }
        }
    }

    private PutawayOrder newPutawayOrder(Long tenantId, InboundOrder order, Long boxId, boolean topup,
                                         String operator) {
        PutawayOrder po = new PutawayOrder();
        po.setTenantId(tenantId);
        po.setDocNo(docNoGenerator.docNo(tenantId, "PUTAWAY", "PAS"));
        po.setInboundOrderId(order.getId());
        po.setInboundBoxId(boxId);
        po.setTopup(topup);
        po.setStatus(PutawayOrder.Status.PENDING);
        po.setCreatedBy(operator);
        po.setUpdatedBy(operator);
        return putawayOrderRepository.save(po);
    }

    private void newPutawayLine(Long tenantId, Long putawayOrderId, Long productId, int plannedQty, boolean asBox,
                                Integer qtyPerBox, String boxBarcode, String operator) {
        PutawayLine pl = new PutawayLine();
        pl.setTenantId(tenantId);
        pl.setPutawayOrderId(putawayOrderId);
        pl.setProductId(productId);
        pl.setPlannedQty(plannedQty);
        pl.setAsBox(asBox);
        pl.setQtyPerBox(qtyPerBox);
        pl.setBoxBarcode(boxBarcode);
        pl.setCreatedBy(operator);
        pl.setUpdatedBy(operator);
        putawayLineRepository.save(pl);
    }

    /** 只读定位（不持锁）：收货新品门须在持单行锁之前执行——门拦截的独立事务
     *  留痕要更新同一单行，持锁时调用会自死锁（深挖十轮实锤）。 */
    private InboundOrder orderPlain(Long tenantId, Long orderId) {
        return orderRepository.findByTenantIdAndId(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + orderId));
    }

    private InboundOrder order(Long tenantId, Long orderId) {
        // 深挖十轮：入库单状态机变更一律行锁取单（并发双收货/双完成/提交 vs 取消串行化）
        return orderRepository.findByTenantIdAndIdLocked(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + orderId));
    }

    private Product product(Long tenantId, Long productId) {
        return productRepository.findByTenantIdAndId(tenantId, productId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "产品不存在: " + productId));
    }

    private BizException illegal(InboundOrder order, String action) {
        return new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                "入库单处于「" + STATUS_LABEL.get(order.getStatus()) + "」状态，不可" + action);
    }

    // ---- 池放行事务边界重构（承接 backend/README §131 登记）----
    // 以下 InPoolTx 包装供订单池/预报池放行在外层持锁事务内以 JDBC savepoint
    // 隔离单步失败：noRollbackFor 使 BizException 不毒化外层事务，失败步的
    // 部分写入由调用方回滚 savepoint 清除，外层仍可提交 RELEASE_HELD 落点。
    // 禁止在无 savepoint 的事务中调用（失败步部分写入会随提交落库）。

    @Transactional(noRollbackFor = BizException.class)
    public InboundOrder createOrderInPoolTx(Long tenantId, CreateInboundCommand cmd,
                                            String operator) {
        return createOrder(tenantId, cmd, operator);
    }

    @Transactional(noRollbackFor = BizException.class)
    public InboundOrder submitInPoolTx(Long tenantId, Long orderId, String operator) {
        return submit(tenantId, orderId, operator);
    }

    @Transactional(noRollbackFor = BizException.class)
    public InboundOrder approveInPoolTx(Long tenantId, Long orderId, String operator) {
        return approve(tenantId, orderId, operator);
    }

    @Transactional(noRollbackFor = BizException.class)
    public InboundOrder cancelInPoolTx(Long tenantId, Long orderId, String operator) {
        return cancel(tenantId, orderId, operator);
    }

    @Transactional(noRollbackFor = BizException.class)
    public InboundOrder completeCancelInPoolTx(Long tenantId, Long orderId, String operator) {
        return completeCancel(tenantId, orderId, operator);
    }
}
