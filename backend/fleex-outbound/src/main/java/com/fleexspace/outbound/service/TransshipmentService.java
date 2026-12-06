package com.fleexspace.outbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.service.TransshipmentGuardService;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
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

    public TransshipmentService(TransshipmentOrderRepository orderRepository,
                                TransshipmentLineRepository lineRepository,
                                TransshipmentBoxRepository boxRepository,
                                TransshipmentTraceRepository traceRepository,
                                ProductRepository productRepository,
                                TransshipmentGuardService guardService,
                                OutboundDocNoGenerator docNoGenerator,
                                TransshipmentTraceRecorder traceRecorder) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.boxRepository = boxRepository;
        this.traceRepository = traceRepository;
        this.productRepository = productRepository;
        this.guardService = guardService;
        this.docNoGenerator = docNoGenerator;
        this.traceRecorder = traceRecorder;
    }

    @Transactional
    public TransshipmentOrder createOrder(Long tenantId, CreateTransshipmentCommand cmd, String operator) {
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
        TransshipmentLine line = lineRepository.findByTenantIdAndId(tenantId, lineId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "转运行不存在: " + lineId));
        TransshipmentOrder order = getOrder(tenantId, line.getTransshipmentOrderId());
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
        TransshipmentLine line = lineRepository.findByTenantIdAndId(tenantId, lineId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "转运行不存在: " + lineId));
        TransshipmentOrder order = getOrder(tenantId, line.getTransshipmentOrderId());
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
}
