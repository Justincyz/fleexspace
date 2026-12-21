package com.fleexspace.outbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.outbound.domain.OutboundLine;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundLineRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 复核工作站（规格 §9.3 / TC-WP05-006/007/008）：扫码与人工录入双通道（同一入口、同一解析），
 * 包裹复核（逐件扫）与复核/验货两条路径写同一 reviewed 标记与 reviewedQty（同一字段、同一语义）。
 * 首次扫码即登记成功——按 SKU/条码解析到本单行即计件，不存在「请重试」的假失败。
 */
@Service
public class ReviewService {

    public enum ReviewPath { PACKAGE_SCAN, INSPECTION }

    public enum EntryChannel { SCAN, MANUAL }

    private final OutboundOrderRepository orderRepository;
    private final OutboundLineRepository lineRepository;
    private final ProductRepository productRepository;

    public ReviewService(OutboundOrderRepository orderRepository,
                         OutboundLineRepository lineRepository,
                         ProductRepository productRepository) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.productRepository = productRepository;
    }

    /**
     * 包裹复核：逐件扫码（或人工录入同一编码）计件；扫满全部行成单量后置 reviewed。
     * 编码按产品条码或 SKU 解析（双通道同解析，TC-WP05-008）。
     */
    @Transactional
    public OutboundOrder scanItem(Long tenantId, Long orderId, String code, EntryChannel channel,
                                  String operator) {
        OutboundOrder order = getOrder(tenantId, orderId);
        assertReviewable(order);
        Product product = productRepository.findByTenantIdAndCustomerId(tenantId, order.getCustomerId()).stream()
                .filter(p -> code.equals(p.getSku()) || code.equals(p.getBarcode()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "商品不存在: " + code));
        OutboundLine line = lineRepository
                .findByTenantIdAndOutboundOrderIdAndProductId(tenantId, orderId, product.getId())
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED,
                        "扫码产品不在本出库单内: " + code));
        if (line.getReviewedQty() >= line.getConfirmedQty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "产品 " + line.getSku() + " 已复核满量，不可重复计件");
        }
        line.setReviewedQty(line.getReviewedQty() + 1);
        line.setUpdatedBy(operator);
        lineRepository.save(line);
        order.setReviewChannel(ReviewPath.PACKAGE_SCAN.name() + "/" + channel.name());
        refreshReviewedFlag(tenantId, order, operator);
        return orderRepository.save(order);
    }

    /** 复核/验货路径：整单验货通过即全量计件，写同一 reviewed 标记（TC-WP05-006）。 */
    @Transactional
    public OutboundOrder inspectOrder(Long tenantId, Long orderId, String operator) {
        OutboundOrder order = getOrder(tenantId, orderId);
        assertReviewable(order);
        for (OutboundLine line : lineRepository.findByTenantIdAndOutboundOrderId(tenantId, orderId)) {
            line.setReviewedQty(line.getConfirmedQty());
            line.setUpdatedBy(operator);
            lineRepository.save(line);
        }
        order.setReviewChannel(ReviewPath.INSPECTION.name());
        refreshReviewedFlag(tenantId, order, operator);
        return orderRepository.save(order);
    }

    private void refreshReviewedFlag(Long tenantId, OutboundOrder order, String operator) {
        boolean allReviewed = lineRepository.findByTenantIdAndOutboundOrderId(tenantId, order.getId()).stream()
                .allMatch(l -> l.getReviewedQty() >= l.getConfirmedQty());
        order.setReviewed(allReviewed);
        order.setUpdatedBy(operator);
        if (allReviewed && order.getWmsStatus() == OutboundOrder.WmsStatus.PICKING) {
            order.setWmsStatus(OutboundOrder.WmsStatus.PENDING_REVIEW);
        }
    }

    private void assertReviewable(OutboundOrder order) {
        // 截单处理中的订单禁止复核（规格 §10.1 / TC-WP06-008 硬拦截，不得仅软警告）
        if (order.getInterceptionStatus() != OutboundOrder.InterceptionStatus.NONE) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单处于截单处理中，禁止复核");
        }
        if (order.getWmsStatus() != OutboundOrder.WmsStatus.PENDING_REVIEW
                && order.getWmsStatus() != OutboundOrder.WmsStatus.PICKING
                && order.getWmsStatus() != OutboundOrder.WmsStatus.PENDING
                && order.getWmsStatus() != OutboundOrder.WmsStatus.PENDING_OUTBOUND) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可复核: " + order.getWmsStatus());
        }
    }

    private OutboundOrder getOrder(Long tenantId, Long orderId) {
        // 深挖十轮：复核计件行锁取单——并发双扫同件不得双计件/超量
        return orderRepository.findByTenantIdAndIdLocked(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
    }
}
