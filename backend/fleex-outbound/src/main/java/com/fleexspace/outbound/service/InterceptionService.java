package com.fleexspace.outbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryLock;
import com.fleexspace.inventory.repo.InventoryLockRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.outbound.domain.InterceptionRequest;
import com.fleexspace.outbound.domain.OutboundLine;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.domain.ReturnToStockLine;
import com.fleexspace.outbound.domain.ReturnToStockOrder;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.repo.InterceptionRequestRepository;
import com.fleexspace.outbound.repo.OutboundExceptionRepository;
import com.fleexspace.outbound.repo.OutboundLineRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.OutboundParcelRepository;
import com.fleexspace.outbound.repo.ReturnToStockLineRepository;
import com.fleexspace.outbound.repo.ReturnToStockOrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 截单全流程（规格 §5.3 / §10.1 / §10.2 #2 #3）：
 * OMS 发起 → 落 WMS 截单处理队列 → WMS 按发起时阶段分流处置：
 * <ul>
 *   <li>未入波次（PRE_WAVE）：货未动，确认 = 直接取消 + 释放锁定，无回库上架单、无费用单；</li>
 *   <li>已入波次 / 已拣货 / 已打包：确认 = 移出波次（在波时）+ 自动生成回库上架单
 *       （逐锁定行记录回库库位与数量）+ 释放锁定 + 订单取消，同一事务闭环；</li>
 *   <li>拒绝：必填拒绝原因，订单状态位清零、继续原出库流程。</li>
 * </ul>
 * 截单一落，订单状态位置 REQUESTED —— 规则波次候选、手工入波、复核、出库四路硬排除
 * （WP-05 已接波次/出库两路，本包补复核一路并接全流程），杜绝领星「截单中被扫入波次
 * 送达待出库、仅软警告」的错发路径。截单单必有终态（COMPLETED / REJECTED），无永冻状态。
 */
@Service
public class InterceptionService {

    public record ReturnToStockView(ReturnToStockOrder order, List<ReturnToStockLine> lines) {
    }

    private final InterceptionRequestRepository requestRepository;
    private final OutboundExceptionRepository exceptionRepository;
    private final ReturnToStockOrderRepository returnOrderRepository;
    private final ReturnToStockLineRepository returnLineRepository;
    private final OutboundOrderRepository orderRepository;
    private final OutboundLineRepository lineRepository;
    private final OutboundParcelRepository parcelRepository;
    private final InventoryLockRepository lockRepository;
    private final InventoryRepository inventoryRepository;
    private final InventoryService inventoryService;
    private final WaveService waveService;
    private final OutboundDocNoGenerator docNoGenerator;
    private final OmsOutboundAccessGuard accessGuard;

    public InterceptionService(InterceptionRequestRepository requestRepository,
                               OutboundExceptionRepository exceptionRepository,
                               ReturnToStockOrderRepository returnOrderRepository,
                               ReturnToStockLineRepository returnLineRepository,
                               OutboundOrderRepository orderRepository,
                               OutboundLineRepository lineRepository,
                               OutboundParcelRepository parcelRepository,
                               InventoryLockRepository lockRepository,
                               InventoryRepository inventoryRepository,
                               InventoryService inventoryService,
                               WaveService waveService,
                               OutboundDocNoGenerator docNoGenerator,
                               OmsOutboundAccessGuard accessGuard) {
        this.requestRepository = requestRepository;
        this.exceptionRepository = exceptionRepository;
        this.returnOrderRepository = returnOrderRepository;
        this.returnLineRepository = returnLineRepository;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.parcelRepository = parcelRepository;
        this.lockRepository = lockRepository;
        this.inventoryRepository = inventoryRepository;
        this.inventoryService = inventoryService;
        this.waveService = waveService;
        this.docNoGenerator = docNoGenerator;
        this.accessGuard = accessGuard;
    }

    // ---------------------------------------------------------------- 发起（OMS）

    /**
     * OMS 发起截单：仅已提交（仓库处理中）的订单可截单。
     * 未提交 → 指引直接取消；已出库/已取消/异常处理中 → 明确拒绝并写明原因与正确路径。
     * 发起成功即落 WMS 截单处理队列，阶段按发起时 WMS 状态快照。
     */
    @Transactional
    public InterceptionRequest requestInterception(Long tenantId, Long orderId, String reason,
                                                   String operator) {
        OutboundOrder order = getOrder(tenantId, orderId);
        switch (order.getOmsStatus()) {
            case DRAFT, PENDING_SUBMIT -> throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单尚未提交，无需截单，请直接取消");
            case SHIPPED -> throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单已出库，不可截单");
            case CANCELLED -> throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单已取消，不可重复截单");
            case ABNORMAL -> throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单处于异常处理中，请先经异常单处置（回主线或取消），不走截单");
            case WAREHOUSE_PROCESSING -> {
                // 继续下方阶段判定
            }
        }
        if (order.getWmsStatus() == OutboundOrder.WmsStatus.ABNORMAL_HOLD) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单处于异常挂起，请先经异常处置（确认异常或移除异常），不走截单");
        }
        if (order.getInterceptionStatus() != OutboundOrder.InterceptionStatus.NONE) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单已有处理中的截单申请，请勿重复发起");
        }
        InterceptionRequest.Stage stage = switch (order.getWmsStatus()) {
            case PENDING -> InterceptionRequest.Stage.PRE_WAVE;
            case PICKING -> InterceptionRequest.Stage.IN_WAVE;
            case PENDING_REVIEW -> InterceptionRequest.Stage.PICKED;
            case PENDING_OUTBOUND -> InterceptionRequest.Stage.PACKED;
            default -> throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可截单: " + order.getWmsStatus());
        };
        InterceptionRequest request = new InterceptionRequest();
        request.setTenantId(tenantId);
        request.setDocNo(docNoGenerator.docNo(tenantId, "INTERCEPTION", "INT"));
        request.setOutboundOrderId(orderId);
        request.setCustomerId(order.getCustomerId());
        request.setWarehouseId(order.getWarehouseId());
        request.setStage(stage);
        request.setStatus(InterceptionRequest.Status.REQUESTED);
        request.setReason(reason);
        request.setCreatedBy(operator);
        request.setUpdatedBy(operator);
        request = requestRepository.save(request);
        order.setInterceptionStatus(OutboundOrder.InterceptionStatus.REQUESTED);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        return request;
    }

    /**
     * OMS 发起截单（深挖二十轮，契约 OMS v1.0.39，承接 frontend §114 登记：
     * 此前仅 WMS 面有发起端点，OMS real 截单按钮禁用）：account 归属客户定界，
     * 他客户单据按不存在处理（404，不泄露存在性，§122 同口径）；
     * 截单语义沿 {@link #requestInterception}，操作人记 OMS 账号。
     */
    @Transactional
    public InterceptionRequest requestInterceptionForCustomer(Long tenantId, String account,
                                                               Long orderId, String reason) {
        var acc = accessGuard.resolveAccount(tenantId, account);
        OutboundOrder order = getOrder(tenantId, orderId);
        if (!acc.getCustomerId().equals(order.getCustomerId())) {
            throw new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId);
        }
        return requestInterception(tenantId, orderId, reason, account);
    }

    // ---------------------------------------------------------------- 确认（WMS）

    /**
     * WMS 确认截单：按阶段分流——PRE_WAVE 直接取消；其余阶段回库上架闭环。
     * 全程同一事务：摘波次 → 生成回库上架单（明细 = 全部锁定行，库位 = 原锁定库位）
     * → 释放锁定（库存可用恢复）→ 订单取消 → 截单单关闭。任何一步失败整体回滚，
     * 不留「锁定已放、单据未关」或「货悬空」的中间态。
     */
    @Transactional
    public InterceptionRequest confirmInterception(Long tenantId, Long requestId, String operator) {
        InterceptionRequest request = getRequest(tenantId, requestId);
        if (request.getStatus() != InterceptionRequest.Status.REQUESTED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "截单单已终态，不可重复确认: " + request.getStatus());
        }
        OutboundOrder order = getOrder(tenantId, request.getOutboundOrderId());
        // 深挖十六轮：异常单 OPEN / 订单异常或已取消时确认截单会使异常单成孤儿
        // （处置回主线复活已取消单、释放取消卡死 OPEN），须先经异常单处置出清
        if (order.getOmsStatus() == OutboundOrder.OmsStatus.ABNORMAL
                || order.getOmsStatus() == OutboundOrder.OmsStatus.CANCELLED
                || exceptionRepository.existsByTenantIdAndOutboundOrderIdAndStatus(
                        tenantId, order.getId(), OutboundException.Status.OPEN)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单存在待处置异常单，请先处置异常后再确认截单: " + order.getDocNo());
        }
        if (request.getStage() == InterceptionRequest.Stage.PRE_WAVE) {
            inventoryService.releaseLock(tenantId, order.getDocNo(), operator);
            request.setCompletionMode(InterceptionRequest.CompletionMode.DIRECT_CANCEL);
        } else {
            if (order.getWaveId() != null) {
                waveService.detachOrderForInterception(tenantId, order.getId(), operator);
                order = getOrder(tenantId, order.getId());
            }
            ReturnToStockOrder returnOrder = buildReturnToStock(tenantId, request, order, operator);
            if (request.getStage() == InterceptionRequest.Stage.PACKED) {
                // 已打包：拆包回架——包裹置移除，货物以回库上架单行为准回到库位
                for (OutboundParcel parcel : parcelRepository
                        .findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, order.getId())) {
                    if (parcel.getStatus() == OutboundParcel.Status.PACKED) {
                        parcel.setStatus(OutboundParcel.Status.REMOVED);
                        parcel.setUpdatedBy(operator);
                        parcelRepository.save(parcel);
                    }
                }
            }
            inventoryService.releaseLock(tenantId, order.getDocNo(), operator);
            request.setCompletionMode(InterceptionRequest.CompletionMode.RETURN_TO_STOCK);
            request.setReturnToStockDocNo(returnOrder.getDocNo());
        }
        order.setOmsStatus(OutboundOrder.OmsStatus.CANCELLED);
        order.setWmsStatus(OutboundOrder.WmsStatus.NOT_SYNCED);
        order.setInterceptionStatus(OutboundOrder.InterceptionStatus.NONE);
        order.setWaveId(null);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        request.setStatus(InterceptionRequest.Status.COMPLETED);
        request.setUpdatedBy(operator);
        return requestRepository.save(request);
    }

    /** 回库上架单：逐 ACTIVE 锁定行成行（产品/数量/原锁定库位/账本行），明细完整可核。 */
    private ReturnToStockOrder buildReturnToStock(Long tenantId, InterceptionRequest request,
                                                  OutboundOrder order, String operator) {
        List<InventoryLock> locks = lockRepository.findByTenantIdAndDocNoAndStatus(
                tenantId, order.getDocNo(), InventoryLock.Status.ACTIVE);
        if (locks.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND,
                    "订单无在锁库存，不可回库上架: " + order.getDocNo());
        }
        Map<Long, String> skuByProduct = lineRepository
                .findByTenantIdAndOutboundOrderId(tenantId, order.getId()).stream()
                .collect(Collectors.toMap(OutboundLine::getProductId, OutboundLine::getSku, (a, b) -> a));
        ReturnToStockOrder returnOrder = new ReturnToStockOrder();
        returnOrder.setTenantId(tenantId);
        returnOrder.setDocNo(docNoGenerator.docNo(tenantId, "RETURN_TO_STOCK", "RTS"));
        returnOrder.setInterceptionRequestId(request.getId());
        returnOrder.setInterceptionDocNo(request.getDocNo());
        returnOrder.setOutboundOrderId(order.getId());
        returnOrder.setWarehouseId(order.getWarehouseId());
        returnOrder.setStatus(ReturnToStockOrder.Status.COMPLETED);
        returnOrder.setCreatedBy(operator);
        returnOrder.setUpdatedBy(operator);
        returnOrder = returnOrderRepository.save(returnOrder);
        for (InventoryLock lock : locks) {
            Inventory row = inventoryRepository.findByTenantIdAndId(tenantId, lock.getInventoryId())
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "锁定对应库存行不存在: " + lock.getInventoryId()));
            ReturnToStockLine line = new ReturnToStockLine();
            line.setTenantId(tenantId);
            line.setReturnOrderId(returnOrder.getId());
            line.setProductId(lock.getProductId());
            line.setSku(skuByProduct.getOrDefault(lock.getProductId(), ""));
            line.setQty(lock.getQty());
            line.setLocationId(row.getLocationId());
            line.setInventoryId(row.getId());
            line.setCreatedBy(operator);
            line.setUpdatedBy(operator);
            returnLineRepository.save(line);
        }
        return returnOrder;
    }

    // ---------------------------------------------------------------- 拒绝（WMS）

    /** WMS 拒绝截单：原因必填（OMS 可见）；订单状态位清零、原流程分毫不动，继续出库。 */
    @Transactional
    public InterceptionRequest rejectInterception(Long tenantId, Long requestId, String rejectReason,
                                                  String operator) {
        if (rejectReason == null || rejectReason.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "拒绝截单必须填写拒绝原因");
        }
        InterceptionRequest request = getRequest(tenantId, requestId);
        if (request.getStatus() != InterceptionRequest.Status.REQUESTED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "截单单已终态，不可拒绝: " + request.getStatus());
        }
        OutboundOrder order = getOrder(tenantId, request.getOutboundOrderId());
        order.setInterceptionStatus(OutboundOrder.InterceptionStatus.NONE);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        request.setStatus(InterceptionRequest.Status.REJECTED);
        request.setRejectReason(rejectReason);
        request.setUpdatedBy(operator);
        return requestRepository.save(request);
    }

    // ---------------------------------------------------------------- 队列与查询

    /** WMS 截单处理队列：本仓全部待处置截单（先进先出）——队列落点，含陈旧申请，不许无声消失。 */
    @Transactional(readOnly = true)
    public List<InterceptionRequest> wmsInterceptionQueue(Long tenantId, Long warehouseId) {
        return requestRepository.findByTenantIdAndWarehouseIdAndStatusOrderByIdAsc(
                tenantId, warehouseId, InterceptionRequest.Status.REQUESTED);
    }

    @Transactional(readOnly = true)
    public List<InterceptionRequest> requestsOfOrder(Long tenantId, Long orderId) {
        return requestRepository.findByTenantIdAndOutboundOrderIdOrderByIdAsc(tenantId, orderId);
    }

    /** 回库上架单及其明细（凭截单单查，入口跳转目标）。 */
    @Transactional(readOnly = true)
    public ReturnToStockView returnToStockOf(Long tenantId, Long requestId) {
        ReturnToStockOrder order = returnOrderRepository
                .findByTenantIdAndInterceptionRequestId(tenantId, requestId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "该截单单无回库上架单: " + requestId));
        return new ReturnToStockView(order,
                returnLineRepository.findByTenantIdAndReturnOrderId(tenantId, order.getId()));
    }

    private InterceptionRequest getRequest(Long tenantId, Long requestId) {
        return requestRepository.findByTenantIdAndIdLocked(tenantId, requestId) // 深挖十轮：截单单行锁
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "截单单不存在: " + requestId));
    }

    private OutboundOrder getOrder(Long tenantId, Long orderId) {
        return orderRepository.findByTenantIdAndIdLocked(tenantId, orderId) // 深挖十轮：订单行锁
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
    }
}
