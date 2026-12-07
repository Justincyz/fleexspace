package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 入库查询口径：状态单源（三端读同一状态字段，TC-WP04-005）与在途数量
 * （规格 §6.1：在途 = 已预报未收货 + 已收货未上架，含部分上架剩余；取消/已完成单不计）。
 */
@Service
public class InboundQueryService {

    private static final List<InboundOrder.Status> IN_TRANSIT_STATUSES = List.of(
            InboundOrder.Status.SUBMITTED, InboundOrder.Status.RECEIVING,
            InboundOrder.Status.RECEIVED, InboundOrder.Status.PUTAWAY_IN_PROGRESS);

    private final InboundOrderRepository orderRepository;
    private final InboundLineRepository lineRepository;

    public InboundQueryService(InboundOrderRepository orderRepository, InboundLineRepository lineRepository) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
    }

    /**
     * WMS 入库单列表（联调轮新增，契约 WMS v1.0.2）：按仓列出入库单，可按状态筛选。
     * WMS 作业台的入库列表此前只有逐单端点（收货/上架），无列表端点，前端联调无从取数，
     * 本方法补齐读口径——只读查询，不改变任何状态口径。
     */
    @Transactional(readOnly = true)
    public List<InboundOrder> listForWarehouse(Long tenantId, Long warehouseId, InboundOrder.Status status) {
        if (status == null) {
            return orderRepository.findByTenantIdAndWarehouseIdOrderByIdDesc(tenantId, warehouseId);
        }
        return orderRepository.findByTenantIdAndWarehouseIdAndStatusOrderByIdDesc(tenantId, warehouseId, status);
    }

    @Transactional(readOnly = true)
    public InboundOrder.Status statusOf(Long tenantId, Long orderId) {
        return orderRepository.findByTenantIdAndId(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + orderId))
                .getStatus();
    }

    @Transactional(readOnly = true)
    public int inTransitQty(Long tenantId, Long customerId, Long warehouseId, Long productId) {
        int total = 0;
        for (InboundOrder order : orderRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndStatusIn(
                tenantId, customerId, warehouseId, IN_TRANSIT_STATUSES)) {
            for (var line : lineRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId())) {
                if (line.getProductId().equals(productId)) {
                    // 规格 §6.1 语义：「已预报未收货」分量逐行钳制 ≥0——超收行该项为 0，
                    // 不得以负数抵消在途（QA 第 5 轮 S3-1）；「已收货未上架」分量恒 ≥0
                    // （上架数不超过实收数），故逐行贡献恒不为负。
                    total += Math.max(0, line.getForecastQty() - line.getReceivedQty())
                            + (line.getReceivedQty() - line.getPutawayQty());
                }
            }
        }
        return total;
    }
}
