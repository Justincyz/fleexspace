package com.fleexspace.outbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.service.TransshipmentGuardService;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.outbound.domain.TransshipmentBox;
import com.fleexspace.outbound.domain.TransshipmentLine;
import com.fleexspace.outbound.domain.TransshipmentOrder;
import com.fleexspace.outbound.domain.TransshipmentTrace;
import com.fleexspace.outbound.repo.TransshipmentBoxRepository;
import com.fleexspace.outbound.repo.TransshipmentLineRepository;
import com.fleexspace.outbound.repo.TransshipmentOrderRepository;
import com.fleexspace.outbound.repo.TransshipmentTraceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 转运全链（规格 §5.5 / TC-WP05-012/013/014），接 WP-04 TransshipmentGuardService 两守卫：
 * 建单（FBA 附件守卫）→ 按箱收货 → 收齐后按行出库 → 已转运。
 * 红线：未收齐禁止出库关单（§10.2 #4）——部分收货状态下出库直接拒绝，单据保持待收、
 * 未收箱的收货入口继续有效；全程不生成费用单、不产生库存，动作全部落流程留痕。
 */
@Service
public class TransshipmentService {

    public record LineSpec(Long productId, List<BigDecimal> boxWeightsKg) {
    }

    public record CreateTransshipmentCommand(Long customerId, Long warehouseId,
                                             TransshipmentGuardService.DestinationType destinationType,
                                             int attachmentCount, List<LineSpec> lines) {
    }

    private final TransshipmentOrderRepository orderRepository;
    private final TransshipmentLineRepository lineRepository;
    private final TransshipmentBoxRepository boxRepository;
    private final TransshipmentTraceRepository traceRepository;
    private final ProductRepository productRepository;
    private final TransshipmentGuardService guardService;
    private final OutboundDocNoGenerator docNoGenerator;
    private final TransshipmentTraceRecorder traceRecorder;
    private final OmsOutboundAccessGuard accessGuard;
    private final WarehouseService warehouseService;

    public TransshipmentService(TransshipmentOrderRepository orderRepository,
                                TransshipmentLineRepository lineRepository,
                                TransshipmentBoxRepository boxRepository,
                                TransshipmentTraceRepository traceRepository,
                                ProductRepository productRepository,
                                TransshipmentGuardService guardService,
                                OutboundDocNoGenerator docNoGenerator,
                                TransshipmentTraceRecorder traceRecorder,
                                OmsOutboundAccessGuard accessGuard,
                                WarehouseService warehouseService) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.boxRepository = boxRepository;
        this.traceRepository = traceRepository;
        this.productRepository = productRepository;
        this.guardService = guardService;
        this.docNoGenerator = docNoGenerator;
        this.traceRecorder = traceRecorder;
        this.accessGuard = accessGuard;
        this.warehouseService = warehouseService;
    }

    @Transactional
    public TransshipmentOrder createOrder(Long tenantId, CreateTransshipmentCommand cmd, String operator) {
        // 停用仓服务端守卫（TC-WP02-001 服务端腿，与入库/出库建单同簇同口径）
        warehouseService.assertWarehouseEnabled(tenantId, cmd.warehouseId());
        guardService.validateDraft(cmd.destinationType(), cmd.attachmentCount());
        if (cmd.lines() == null || cmd.lines().isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "转运单至少需要一行");
        }
        TransshipmentOrder order = new TransshipmentOrder();
        order.setTenantId(tenantId);
        order.setDocNo(docNoGenerator.docNo(tenantId, "TRANSSHIPMENT", "TOO"));
        order.setCustomerId(cmd.customerId());
        order.setWarehouseId(cmd.warehouseId());
        order.setDestinationType(cmd.destinationType().name());
        order.setAttachmentCount(cmd.attachmentCount());
        order.setStatus(TransshipmentOrder.Status.PENDING_RECEIPT);
        order.setCreatedBy(operator);
        order.setUpdatedBy(operator);
        order = orderRepository.save(order);
        for (LineSpec spec : cmd.lines()) {
            if (spec.boxWeightsKg() == null || spec.boxWeightsKg().isEmpty()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "转运行至少一箱");
            }
            Product product = productRepository.findByTenantIdAndId(tenantId, spec.productId())
                    .filter(p -> p.getCustomerId().equals(cmd.customerId()))
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "产品不存在或不属于该客户: " + spec.productId()));
            TransshipmentLine line = new TransshipmentLine();
            line.setTenantId(tenantId);
            line.setTransshipmentOrderId(order.getId());
            line.setProductId(product.getId());
            line.setSku(product.getSku());
            line.setBoxCount(spec.boxWeightsKg().size());
            line.setReceivedBoxCount(0);
            line.setRelabelQty(0);
            line.setStatus(TransshipmentLine.Status.PENDING_RECEIPT);
            line.setCreatedBy(operator);
            line.setUpdatedBy(operator);
            line = lineRepository.save(line);
            int boxNo = 1;
            for (BigDecimal weight : spec.boxWeightsKg()) {
                TransshipmentBox box = new TransshipmentBox();
                box.setTenantId(tenantId);
                box.setTransshipmentLineId(line.getId());
                box.setBoxNo(boxNo++);
                box.setBoxWeightKg(weight);
                box.setReceived(false);
                box.setShipped(false);
                box.setCreatedBy(operator);
                box.setUpdatedBy(operator);
                boxRepository.save(box);
            }
        }
        trace(tenantId, order, "CREATE", null, order.getStatus().name(), "建单", operator);
        return order;
    }

    /**
     * 按箱收货：一次至少收 1 箱（TC-WP05-014 约束）；按箱号顺序收未收箱。
     * 收齐全部行全部箱 → RECEIVED；部分 → PARTIALLY_RECEIVED（待收队列保留未收箱入口）。
     */
    @Transactional
    public TransshipmentOrder receiveBoxes(Long tenantId, Long lineId, int boxCount, String operator) {
        if (boxCount < 1) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "收货箱数至少为 1，不可提交 0 箱收货");
        }
        // 深挖十轮：行→单行锁序串行化收货/出库（并发双收/双出不得超量）
        TransshipmentLine line = lineRepository.findByTenantIdAndIdLocked(tenantId, lineId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "转运行不存在: " + lineId));
        TransshipmentOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, line.getTransshipmentOrderId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "转运单不存在"));
        if (order.getStatus() == TransshipmentOrder.Status.SHIPPED
                || order.getStatus() == TransshipmentOrder.Status.PARTIALLY_SHIPPED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "转运单已进入出库阶段，不可再收货: " + order.getStatus());
        }
        List<TransshipmentBox> boxes = boxRepository
                .findByTenantIdAndTransshipmentLineIdOrderByBoxNo(tenantId, lineId);
        List<TransshipmentBox> pending = boxes.stream().filter(b -> !b.isReceived()).toList();
        if (boxCount > pending.size()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "待收箱仅 " + pending.size() + " 箱，不可收 " + boxCount + " 箱");
        }
        for (TransshipmentBox box : pending.subList(0, boxCount)) {
            box.setReceived(true);
            box.setUpdatedBy(operator);
            boxRepository.save(box);
        }
        line.setReceivedBoxCount(line.getReceivedBoxCount() + boxCount);
        line.setStatus(line.getReceivedBoxCount() >= line.getBoxCount()
                ? TransshipmentLine.Status.RECEIVED : TransshipmentLine.Status.RECEIVING);
        line.setUpdatedBy(operator);
        lineRepository.save(line);
        String from = order.getStatus().name();
        order.setStatus(allReceived(tenantId, order.getId())
                ? TransshipmentOrder.Status.RECEIVED : TransshipmentOrder.Status.PARTIALLY_RECEIVED);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        trace(tenantId, order, "RECEIVE", from, order.getStatus().name(),
                "行 " + line.getSku() + " 收 " + boxCount + " 箱", operator);
        return order;
    }

    /**
     * 按行出库（TC-WP05-013/014）：整单收齐后才可出库——任一行未收齐即拒绝且单据保持待收；
     * 出库按行推进，全部行出完才关单（SHIPPED），中间态为 PARTIALLY_SHIPPED（部分转运）。
     * relabelQty 为实际换标件数，随出库登记为计费留痕基数（金额属 WP-07）。
     */
    @Transactional
    public TransshipmentOrder shipLine(Long tenantId, Long lineId, int relabelQty, String operator) {
        // 深挖十轮：行→单行锁序串行化收货/出库（并发双收/双出不得超量）
        TransshipmentLine line = lineRepository.findByTenantIdAndIdLocked(tenantId, lineId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "转运行不存在: " + lineId));
        TransshipmentOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, line.getTransshipmentOrderId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "转运单不存在"));
        if (!allReceived(tenantId, order.getId())) {
            // 拦截事实走独立事务留痕：本方法随异常回滚，留痕不得一同消失
            traceRecorder.recordBlocked(tenantId, order.getId(), order.getStatus().name(),
                    "未收齐禁止出库关单：行 " + line.getSku() + " 已收 " + line.getReceivedBoxCount()
                            + "/" + line.getBoxCount() + " 箱", operator);
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "未收齐禁止出库关单：尚有箱未到仓（行 " + line.getSku() + " 已收 "
                            + line.getReceivedBoxCount() + "/" + line.getBoxCount() + " 箱），未收箱保留收货入口");
        }
        if (line.getStatus() == TransshipmentLine.Status.SHIPPED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "本行已出库");
        }
        for (TransshipmentBox box : boxRepository
                .findByTenantIdAndTransshipmentLineIdOrderByBoxNo(tenantId, lineId)) {
            box.setShipped(true);
            box.setUpdatedBy(operator);
            boxRepository.save(box);
        }
        line.setRelabelQty(Math.max(0, relabelQty));
        line.setStatus(TransshipmentLine.Status.SHIPPED);
        // 计费留痕（TC-WP05-012）：拣货基数 = 逐箱重量、散箱标记、实际换标件数；金额 WP-07 计算，本链不生成费用单
        String weights = boxRepository.findByTenantIdAndTransshipmentLineIdOrderByBoxNo(tenantId, lineId)
                .stream().map(b -> b.getBoxWeightKg() == null ? "?" : b.getBoxWeightKg().toPlainString())
                .reduce((a, b) -> a + "," + b).orElse("");
        line.setFeeTraceNote("箱重(kg)=" + weights + "; 散箱出库=" + line.getBoxCount()
                + "箱; 实际换标件数=" + line.getRelabelQty());
        line.setUpdatedBy(operator);
        lineRepository.save(line);
        String from = order.getStatus().name();
        boolean allShipped = lineRepository.findByTenantIdAndTransshipmentOrderId(tenantId, order.getId())
                .stream().allMatch(l -> l.getStatus() == TransshipmentLine.Status.SHIPPED);
        order.setStatus(allShipped
                ? TransshipmentOrder.Status.SHIPPED : TransshipmentOrder.Status.PARTIALLY_SHIPPED);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        trace(tenantId, order, "SHIP_LINE", from, order.getStatus().name(),
                "行 " + line.getSku() + " 出库，换标 " + line.getRelabelQty() + " 件", operator);
        return order;
    }

    private boolean allReceived(Long tenantId, Long orderId) {
        return lineRepository.findByTenantIdAndTransshipmentOrderId(tenantId, orderId).stream()
                .allMatch(l -> l.getReceivedBoxCount() >= l.getBoxCount());
    }

    private void trace(Long tenantId, TransshipmentOrder order, String action, String from, String to,
                       String remark, String operator) {
        TransshipmentTrace trace = new TransshipmentTrace();
        trace.setTenantId(tenantId);
        trace.setTransshipmentOrderId(order.getId());
        trace.setAction(action);
        trace.setFromStatus(from);
        trace.setToStatus(to);
        trace.setRemark(remark);
        trace.setCreatedBy(operator);
        trace.setUpdatedBy(operator);
        traceRepository.save(trace);
    }

    @Transactional(readOnly = true)
    public TransshipmentOrder getOrder(Long tenantId, Long orderId) {
        return orderRepository.findByTenantIdAndId(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "转运单不存在: " + orderId));
    }

    @Transactional(readOnly = true)
    public List<TransshipmentTrace> traces(Long tenantId, Long orderId) {
        return traceRepository.findByTenantIdAndTransshipmentOrderId(tenantId, orderId);
    }

    @Transactional(readOnly = true)
    public List<TransshipmentLine> lines(Long tenantId, Long orderId) {
        return lineRepository.findByTenantIdAndTransshipmentOrderId(tenantId, orderId);
    }

    // ---------------------------------------------------------- REST 适配（转运单 REST 端点补齐包）
    // 本节只做范围守卫与视图组装，业务口径全部复用上方既有方法，不新立规则：
    // OMS 账号→客户范围与出库单同口径（accessGuard.resolveAccount 定归属；
    // 账号不存在 404 ACCOUNT_NOT_FOUND，他人单据 403 FORBIDDEN）；
    // WMS 仓库维度与出库单行级详情同口径（单据不属入参仓库按 404 处理，不泄露他仓单据存在性）。
    // 计费留痕查询口径：转运全程不生成费用单（上方红线），计费基数留痕经本视图下发——
    // lines[].line.feeTraceNote（逐箱重量/散箱/实际换标件数）+ traces[]（含 SHIP_BLOCKED 拦截留痕）。

    /** 转运行视图：行 + 逐箱明细（收货/出库进度按箱可见）。 */
    public record LineView(TransshipmentLine line, List<TransshipmentBox> boxes) {
    }

    /** 转运单详情视图：单头 + 行视图 + 全程留痕。 */
    public record TransshipmentView(TransshipmentOrder order, List<LineView> lines,
                                    List<TransshipmentTrace> traces) {
    }

    @Transactional(readOnly = true)
    public TransshipmentView getView(Long tenantId, Long orderId) {
        TransshipmentOrder order = getOrder(tenantId, orderId);
        List<LineView> lineViews = lines(tenantId, orderId).stream()
                .map(l -> new LineView(l, boxRepository
                        .findByTenantIdAndTransshipmentLineIdOrderByBoxNo(tenantId, l.getId())))
                .toList();
        return new TransshipmentView(order, lineViews, traces(tenantId, orderId));
    }

    /**
     * OMS 建单（账号范围版）：先过子账号角色断言（D0004 同口径，总控裁定——管理员直通，
     * 子账号角色须含「转运管理 / 转运单」节点或其子孙，见 OmsOutboundAccessGuard），
     * 再核账号归属客户须与单据客户一致，操作者记账号名（与出库单建单同口径）。
     */
    @Transactional
    public TransshipmentOrder createOrderForAccount(Long tenantId, CreateTransshipmentCommand cmd,
                                                    String account) {
        var acc = accessGuard.assertCanCreateTransshipment(tenantId, account);
        if (!acc.getCustomerId().equals(cmd.customerId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "账号与单据客户不一致，不可代建单");
        }
        if (cmd.destinationType() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "目的地类型（destinationType）必填：FBA / OTHER");
        }
        return createOrder(tenantId, cmd, account);
    }

    /** OMS 列表（客户维度）：范围由账号归属决定，不接受自报 customerId 扩权；status 非空按状态筛选。 */
    @Transactional(readOnly = true)
    public List<TransshipmentOrder> listForAccount(Long tenantId, String account,
                                                   TransshipmentOrder.Status status) {
        var acc = accessGuard.resolveAccount(tenantId, account);
        if (status == null) {
            return orderRepository.findByTenantIdAndCustomerId(tenantId, acc.getCustomerId());
        }
        return orderRepository.findByTenantIdAndCustomerIdAndStatus(tenantId, acc.getCustomerId(), status);
    }

    /** OMS 详情（账号范围版）：单据属他人客户抛 FORBIDDEN（与出库单详情同一文案口径）。 */
    @Transactional(readOnly = true)
    public TransshipmentView getViewForAccount(Long tenantId, String account, Long orderId) {
        var acc = accessGuard.resolveAccount(tenantId, account);
        TransshipmentOrder order = getOrder(tenantId, orderId);
        if (!acc.getCustomerId().equals(order.getCustomerId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "账号与单据客户不一致，不可查看他人单据");
        }
        return getView(tenantId, orderId);
    }

    /** WMS 列表（仓库维度）：本仓全量台账，status 非空按状态筛选（与出库单列表同口径）。 */
    @Transactional(readOnly = true)
    public List<TransshipmentOrder> listForWarehouse(Long tenantId, Long warehouseId,
                                                     TransshipmentOrder.Status status) {
        if (status == null) {
            return orderRepository.findByTenantIdAndWarehouseId(tenantId, warehouseId);
        }
        return orderRepository.findByTenantIdAndWarehouseIdAndStatus(tenantId, warehouseId, status);
    }

    /** WMS 详情（仓库维度）：单据不属入参仓库按不存在处理（NOT_FOUND）。 */
    @Transactional(readOnly = true)
    public TransshipmentView getViewForWarehouse(Long tenantId, Long warehouseId, Long orderId) {
        TransshipmentOrder order = getOrder(tenantId, orderId);
        if (!order.getWarehouseId().equals(warehouseId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "转运单不存在: " + orderId);
        }
        return getView(tenantId, orderId);
    }

    /** WMS 逐箱收货（路径一致性版）：行必须属于路径上的单据，否则按行不存在处理；业务口径走 receiveBoxes。 */
    @Transactional
    public TransshipmentOrder receiveBoxesInOrder(Long tenantId, Long orderId, Long lineId,
                                                  int boxCount, String operator) {
        assertLineBelongs(tenantId, orderId, lineId);
        return receiveBoxes(tenantId, lineId, boxCount, operator);
    }

    /** WMS 按行出库/关单（路径一致性版）：行归属校验同上；未收齐守卫口径走 shipLine 原文透出。 */
    @Transactional
    public TransshipmentOrder shipLineInOrder(Long tenantId, Long orderId, Long lineId,
                                              int relabelQty, String operator) {
        assertLineBelongs(tenantId, orderId, lineId);
        return shipLine(tenantId, lineId, relabelQty, operator);
    }

    private void assertLineBelongs(Long tenantId, Long orderId, Long lineId) {
        TransshipmentLine line = lineRepository.findByTenantIdAndId(tenantId, lineId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "转运行不存在: " + lineId));
        if (!line.getTransshipmentOrderId().equals(orderId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "转运行不存在: " + lineId);
        }
    }
}
