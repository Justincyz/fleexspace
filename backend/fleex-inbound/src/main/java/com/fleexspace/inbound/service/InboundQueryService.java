package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundDiscrepancyRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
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
    private final InboundDiscrepancyRepository discrepancyRepository;

    public InboundQueryService(InboundOrderRepository orderRepository, InboundLineRepository lineRepository,
                               InboundDiscrepancyRepository discrepancyRepository) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.discrepancyRepository = discrepancyRepository;
    }

    /**
     * 入库单行级详情（单头 + 明细行 + 差异/补收记录行）：列表端点只回单头，前端 real 模式
     * 行数据（预报/实收/已上架）无从取数（frontend/README §16.6 登记限制），本方法补行级读口径。
     * 明细行的预报/实收/已上架三量在 InboundLine 上；库位/批次不在入库行上——上架落点经
     * 既有上架单端点（GET /inbound-orders/{id}/putaway-orders 与 /putaway-orders/{id}/lines）取。
     */
    public record InboundOrderDetail(InboundOrder order, List<InboundLine> lines,
                                     List<InboundDiscrepancy> discrepancies) {
    }

    /**
     * 按仓取入库单行级详情：数据范围与列表端点同口径（仓库维度）——单据不属于入参仓库时
     * 按不存在处理（NOT_FOUND，不泄露他仓单据存在性）。
     */
    @Transactional(readOnly = true)
    public InboundOrderDetail getDetailForWarehouse(Long tenantId, Long warehouseId, Long orderId) {
        InboundOrder order = orderRepository.findByTenantIdAndId(tenantId, orderId)
                .filter(o -> o.getWarehouseId().equals(warehouseId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + orderId));
        return new InboundOrderDetail(order,
                lineRepository.findByTenantIdAndInboundOrderId(tenantId, orderId),
                discrepancyRepository.findByTenantIdAndInboundOrderId(tenantId, orderId));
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

    /** 分页响应（与客户分页 CustomerPage 同形）：items 为本页单头，total 为同口径总数。 */
    public record InboundOrderPage(List<InboundOrder> items, long total, int page, int size) {
    }

    /**
     * OMP 入库单列表（租户维度监管，目录/列表端点补齐包新增）：status / customerId /
     * warehouseId 可选筛选（null = 不过滤），按 id 降序服务端分页；供运维处置页拉
     * CANCELLING 清单做行级完成取消（此前 OMP 只有逐单端点，清单无从取数）。
     * 分页口径与 CustomerService.pageCustomers 一致：page 0 起、size 1~200，参数非法
     * 直接拒绝不静默钳制。只回单头，行级数据走既有详情端点。
     */
    @Transactional(readOnly = true)
    public InboundOrderPage pageForTenant(Long tenantId, InboundOrder.Status status, Long customerId,
                                          Long warehouseId, int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        Page<InboundOrder> result = orderRepository.pageForTenant(
                tenantId, status, customerId, warehouseId, PageRequest.of(page, size));
        return new InboundOrderPage(result.getContent(), result.getTotalElements(), page, size);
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
