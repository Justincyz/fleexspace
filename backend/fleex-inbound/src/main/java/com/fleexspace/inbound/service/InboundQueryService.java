package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundBox;
import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundBoxRepository;
import com.fleexspace.inbound.repo.InboundDiscrepancyRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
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
    private final InboundBoxRepository boxRepository;
    private final OmsAccountService omsAccountService;

    public InboundQueryService(InboundOrderRepository orderRepository, InboundLineRepository lineRepository,
                               InboundDiscrepancyRepository discrepancyRepository,
                               InboundBoxRepository boxRepository, OmsAccountService omsAccountService) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.discrepancyRepository = discrepancyRepository;
        this.boxRepository = boxRepository;
        this.omsAccountService = omsAccountService;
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

    /**
     * OMS 入库单列表（客户维度，契约 OMS v1.0.14 新增）：客户范围由登录账号归属决定
     * （OmsAccountService.getAccount，与 OMS 出库列表同口径）——不接受客户端自报
     * customerId 扩权，客户只能见自己的单；账号不存在抛 ACCOUNT_NOT_FOUND。
     * 筛选面与前端入库页筛选行逐项对齐（frontend/README §29）：status / warehouseId
     * 可选，keyword 命中单号（docNo）或跟踪号（trackingNo、大小写不敏感子串），
     * 创建时间窗 [createdFrom, createdTo] 双闭（仓内流水列表先例，未给的一端以哨兵
     * 收口）；from 晚于 to 直接拒绝不静默。分页口径与 pageForTenant 一致
     * （page 0 起、size 1~200，非法直接拒绝）。只回单头，行级走详情端点。
     */
    @Transactional(readOnly = true)
    public InboundOrderPage pageForCustomer(Long tenantId, String account, InboundOrder.Status status,
                                            Long warehouseId, String keyword,
                                            Instant createdFrom, Instant createdTo, int page, int size) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        if (createdFrom != null && createdTo != null && createdFrom.isAfter(createdTo)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "创建时间窗非法：createdFrom 须不晚于 createdTo（收到 from=" + createdFrom
                            + ", to=" + createdTo + "）");
        }
        String keywordPattern = keyword == null || keyword.isBlank()
                ? null : "%" + escapeLike(keyword.trim().toLowerCase()) + "%";
        Instant fromBound = createdFrom == null ? Instant.EPOCH : createdFrom;
        Instant toBound = createdTo == null ? Instant.parse("9999-12-31T23:59:59Z") : createdTo;
        Page<InboundOrder> result = orderRepository.pageForCustomer(
                tenantId, acc.getCustomerId(), status, warehouseId, keywordPattern,
                fromBound, toBound, PageRequest.of(page, size));
        return new InboundOrderPage(result.getContent(), result.getTotalElements(), page, size);
    }

    /** OMS 客户详情（单头 + 行三量 + 箱明细 + 差异行）：收货/上架进度即行上的实收/已上架量。 */
    public record InboundOrderCustomerDetail(InboundOrder order, List<InboundLine> lines,
                                             List<InboundBox> boxes,
                                             List<InboundDiscrepancy> discrepancies) {
    }

    /**
     * OMS 入库单行级详情（客户维度，契约 OMS v1.0.14 新增）：范围守卫与列表同口径
     * （账号定归属客户）；单据不存在、或单据属他人客户，一律按不存在处理
     * （NOT_FOUND，不泄露他客户单据存在性——与 getDetailForWarehouse 的仓库维度
     * 先例同口径）。
     */
    @Transactional(readOnly = true)
    public InboundOrderCustomerDetail getDetailForCustomer(Long tenantId, String account, Long orderId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        InboundOrder order = orderRepository.findByTenantIdAndId(tenantId, orderId)
                .filter(o -> o.getCustomerId().equals(acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + orderId));
        return new InboundOrderCustomerDetail(order,
                lineRepository.findByTenantIdAndInboundOrderId(tenantId, orderId),
                boxRepository.findByTenantIdAndInboundOrderId(tenantId, orderId),
                discrepancyRepository.findByTenantIdAndInboundOrderId(tenantId, orderId));
    }

    @Transactional(readOnly = true)
    public InboundOrder.Status statusOf(Long tenantId, Long orderId) {
        return orderRepository.findByTenantIdAndId(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + orderId))
                .getStatus();
    }

    /**
     * OMS 状态读面（深挖三轮 id 型端点归属）：账号定归属客户，他客户单据按
     * 不存在处理（404）；OMP 状态面维持租户维度 {@link #statusOf} 不变。
     */
    @Transactional(readOnly = true)
    public InboundOrder.Status statusOfForCustomer(Long tenantId, String account, Long orderId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        return orderRepository.findByTenantIdAndId(tenantId, orderId)
                .filter(o -> o.getCustomerId().equals(acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + orderId))
                .getStatus();
    }

    /**
     * 客户在途总量（D-53-01）：与逐产品 {@link #inTransitQty} 同一单据口径
     * （状态集 + 逐行超收钳制），供 OMS 首页/库存报表汇总消费；
     * warehouseIds 为 null = 不限仓库，非空 = 仅集合内（账号仓库范围收窄），
     * 空集 = 0。
     */
    @Transactional(readOnly = true)
    public long inTransitQtyForCustomer(Long tenantId, Long customerId,
                                        java.util.Collection<Long> warehouseIds) {
        if (warehouseIds == null) {
            return lineRepository.sumInTransitQtyByCustomer(tenantId, customerId, IN_TRANSIT_STATUSES);
        }
        if (warehouseIds.isEmpty()) {
            return 0L;
        }
        return lineRepository.sumInTransitQtyByCustomerAndWarehouses(
                tenantId, customerId, IN_TRANSIT_STATUSES, warehouseIds);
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

    /**
     * 客户在途逐仓 × 产品聚合（契约缺口三面，frontend §103）：与
     * {@link #inTransitQty} 同状态集同逐行钳制，只回在途 > 0 的粒度；
     * warehouseIds null = 不限、空集 = 空结果（账号仓库范围收窄同汇总口径）。
     */
    @Transactional(readOnly = true)
    public java.util.Map<com.fleexspace.inventory.service.InTransitQtyPort.WarehouseProduct, Long>
            inTransitByWarehouseProduct(Long tenantId, Long customerId,
                                        java.util.Collection<Long> warehouseIds) {
        if (warehouseIds != null && warehouseIds.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<com.fleexspace.inventory.service.InTransitQtyPort.WarehouseProduct, Long> out =
                new java.util.HashMap<>();
        for (InboundOrder order : orderRepository.findByTenantIdAndCustomerIdAndStatusIn(
                tenantId, customerId, IN_TRANSIT_STATUSES)) {
            if (warehouseIds != null && !warehouseIds.contains(order.getWarehouseId())) {
                continue;
            }
            for (var line : lineRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId())) {
                long qty = Math.max(0, line.getForecastQty() - line.getReceivedQty())
                        + (line.getReceivedQty() - line.getPutawayQty());
                if (qty > 0) {
                    out.merge(new com.fleexspace.inventory.service.InTransitQtyPort.WarehouseProduct(
                            order.getWarehouseId(), line.getProductId()), qty, Long::sum);
                }
            }
        }
        return out;
    }

    /** LIKE 通配符转义（深挖 §118，同 AuditService 口径）：%/_/\ 按字面匹配。 */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
