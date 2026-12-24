package com.fleexspace.outbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.InterceptionRequest;
import com.fleexspace.outbound.repo.InterceptionRequestRepository;
import com.fleexspace.outbound.repo.OutboundExceptionRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 出库异常处置（TC-WP05-005 的出清路径）：波次内确认异常必须填原因，落异常单
 * （类型 + 原因双列、OMS 可见），且异常单自带处置入口——回待处理（回主线）或
 * 释放锁定并取消（出清）。领星缺陷「确认异常后无处置入口、队列无原因列」在此闭环。
 */
@Service
public class OutboundExceptionService {

    private final OutboundExceptionRepository exceptionRepository;
    private final InterceptionRequestRepository interceptionRepository;
    private final OutboundOrderRepository orderRepository;
    private final InventoryService inventoryService;
    private final OutboundDocNoGenerator docNoGenerator;

    private final com.fleexspace.platform.service.WarningEvaluationService warningEvaluationService;

    public OutboundExceptionService(OutboundExceptionRepository exceptionRepository,
                                    InterceptionRequestRepository interceptionRepository,
                                    OutboundOrderRepository orderRepository,
                                    InventoryService inventoryService,
                                    OutboundDocNoGenerator docNoGenerator,
                                    com.fleexspace.platform.service.WarningEvaluationService warningEvaluationService) {
        this.exceptionRepository = exceptionRepository;
        this.interceptionRepository = interceptionRepository;
        this.orderRepository = orderRepository;
        this.inventoryService = inventoryService;
        this.docNoGenerator = docNoGenerator;
        this.warningEvaluationService = warningEvaluationService;
    }

    /** 确认异常：订单须处于异常挂起（已标记异常移出波次）；原因必填。 */
    @Transactional
    public OutboundException confirmAbnormal(Long tenantId, Long orderId, String reason, String operator) {
        if (reason == null || reason.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "确认异常必须填写异常原因");
        }
        // 深挖十轮：订单行锁串行化确认异常；同单已有 OPEN 确认异常单时拒绝重复落单
        // （双 OPEN 时处置一张回主线、另一张仍可释放取消已回主线/已出库订单，落点失控）。
        OutboundOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
        if (order.getWmsStatus() != OutboundOrder.WmsStatus.ABNORMAL_HOLD) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅异常挂起的订单可确认异常，当前: " + order.getWmsStatus());
        }
        if (exceptionRepository.existsByTenantIdAndOutboundOrderIdAndTypeAndStatus(
                tenantId, orderId, OutboundException.Type.ABNORMAL_CONFIRMED,
                OutboundException.Status.OPEN)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "本单已有待处置的确认异常单，请经异常单处置出清，勿重复确认");
        }
        OutboundException exception = new OutboundException();
        exception.setTenantId(tenantId);
        exception.setDocNo(docNoGenerator.docNo(tenantId, "OUTBOUND_EXCEPTION", "OEX"));
        exception.setOutboundOrderId(orderId);
        exception.setType(OutboundException.Type.ABNORMAL_CONFIRMED);
        exception.setReason(reason);
        exception.setStatus(OutboundException.Status.OPEN);
        exception.setOmsVisible(true);
        exception.setCreatedBy(operator);
        exception.setUpdatedBy(operator);
        exception = exceptionRepository.save(exception);
        order.setOmsStatus(OutboundOrder.OmsStatus.ABNORMAL);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        // 预警即时评估（P0009）：异常确认即评估「订单异常（一件代发）」。
        warningEvaluationService.evaluate(tenantId,
                new com.fleexspace.platform.service.WarningEvaluationService.Fact(
                        com.fleexspace.platform.domain.WarningCondition.ORDER_EXCEPTION_DROPSHIP,
                        order.getDocNo(), "OUTBOUND_ORDER", order.getWarehouseId(), order.getCustomerId(),
                        com.fleexspace.platform.service.WarningEvaluationService.JobTimestamps.empty()),
                operator);
        return exception;
    }

    /**
     * 异常处置（出清路径）：
     * RETURN_TO_PENDING —— 异常单关闭、订单回 WMS 待处理重走主线（校验类异常改址/改渠道后亦走此路回待提交）；
     * RELEASE_AND_CANCEL —— 释放全部锁定（留痕）、订单取消，异常单关闭。
     */
    @Transactional
    public OutboundException dispose(Long tenantId, Long exceptionId,
                                     OutboundException.Disposition disposition, String note,
                                     String operator) {
        // 深挖十轮：异常单→订单行锁序串行化处置（并发双处置恰一出清）
        OutboundException exception = exceptionRepository.findByTenantIdAndIdLocked(tenantId, exceptionId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "异常单不存在: " + exceptionId));
        if (exception.getStatus() != OutboundException.Status.OPEN) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "异常单已关闭: " + exception.getStatus());
        }
        OutboundOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, exception.getOutboundOrderId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在"));
        if (order.getOmsStatus() == OutboundOrder.OmsStatus.SHIPPED
                || order.getWmsStatus() == OutboundOrder.WmsStatus.SHIPPED) {
            // 深挖十轮：出库后实扣类异常（余额为负/超限）货已出仓不可回滚——
            // 处置只关异常单（出清=充值/授信恢复后确认关闭），绝不复活/取消已出库订单，
            // 也不因无锁定可释放而让异常单永远卡在 OPEN 无出清路径（异常必有落点）。
            exception.setStatus(OutboundException.Status.RESOLVED);
            exception.setDisposition(disposition);
            exception.setDispositionNote(note);
            exception.setUpdatedBy(operator);
            return exceptionRepository.save(exception);
        }
        switch (disposition) {
            case RETURN_TO_PENDING -> {
                if (exception.getType() == OutboundException.Type.ZONE_WEIGH_VALIDATION
                        || exception.getType() == OutboundException.Type.ROUTING_FAILED) {
                    // 校验/选仓类异常从未锁定：回待提交，改址/改渠道或补货/维护 zone 后重新 submit
                    order.setOmsStatus(OutboundOrder.OmsStatus.PENDING_SUBMIT);
                    order.setWmsStatus(OutboundOrder.WmsStatus.NOT_SYNCED);
                } else {
                    order.setOmsStatus(OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING);
                    order.setWmsStatus(OutboundOrder.WmsStatus.PENDING);
                }
                exception.setStatus(OutboundException.Status.RESOLVED);
            }
            case RELEASE_AND_CANCEL -> {
                // 校验类异常从未锁定（F1），无锁定可释放；波次确认异常的订单有锁定，须释放并留痕
                if (exception.getType() != OutboundException.Type.ZONE_WEIGH_VALIDATION
                        && exception.getType() != OutboundException.Type.ROUTING_FAILED) {
                    inventoryService.releaseForAbnormal(tenantId, order.getDocNo(),
                            "异常处置释放: " + exception.getReason(), operator);
                }
                order.setOmsStatus(OutboundOrder.OmsStatus.CANCELLED);
                order.setWmsStatus(OutboundOrder.WmsStatus.NOT_SYNCED);
                // 深挖十六轮：截单中异常处置取消须同事务收口截单单——此前截单单
                // 永久停在队列且确认路径因锁定已释放而死，成无主孤儿单
                interceptionRepository.findByTenantIdAndOutboundOrderIdAndStatus(
                                tenantId, order.getId(), InterceptionRequest.Status.REQUESTED)
                        .ifPresent(req -> {
                            req.setStatus(InterceptionRequest.Status.CANCELLED);
                            req.setRejectReason("异常处置释放取消，截单单随订单取消收口");
                            req.setUpdatedBy(operator);
                            interceptionRepository.save(req);
                        });
                order.setInterceptionStatus(OutboundOrder.InterceptionStatus.NONE);
                exception.setStatus(OutboundException.Status.CANCELLED);
            }
        }
        exception.setDisposition(disposition);
        exception.setDispositionNote(note);
        exception.setUpdatedBy(operator);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        return exceptionRepository.save(exception);
    }
}
