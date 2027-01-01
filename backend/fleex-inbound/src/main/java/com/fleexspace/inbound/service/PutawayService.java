package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayLine;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.repo.InboundDiscrepancyRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.PutawayLineRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * 上架执行（WP-03 接入点 §6.4）：上架完成时点调用库存内核 putaway 入账（批次号 = 上架完成日，仓库时区）；
 * 部分上架只入已上架部分、不生成费用单；全部上架完成 → 入库单 COMPLETED + 生成入库费用单（且仅一次，
 * 重复触发幂等）；补收上架完成 → 生成补充费用单 + 少收差异闭环（TC-WP04-001/003/008）。
 * 箱形态行（asBox）落箱库存、不进产品库存账本（TC-WP04-016）。
 */
@Service
public class PutawayService {

    private final PutawayOrderRepository putawayOrderRepository;
    private final PutawayLineRepository putawayLineRepository;
    private final InboundOrderRepository orderRepository;
    private final InboundLineRepository lineRepository;
    private final InboundDiscrepancyRepository discrepancyRepository;
    private final InventoryService inventoryService;
    private final BoxInventoryService boxInventoryService;
    private final FeeDocumentService feeDocumentService;
    private final WarehouseRepository warehouseRepository;

    public PutawayService(PutawayOrderRepository putawayOrderRepository, PutawayLineRepository putawayLineRepository,
                          InboundOrderRepository orderRepository, InboundLineRepository lineRepository,
                          InboundDiscrepancyRepository discrepancyRepository, InventoryService inventoryService,
                          BoxInventoryService boxInventoryService, FeeDocumentService feeDocumentService,
                          WarehouseRepository warehouseRepository) {
        this.putawayOrderRepository = putawayOrderRepository;
        this.putawayLineRepository = putawayLineRepository;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.discrepancyRepository = discrepancyRepository;
        this.inventoryService = inventoryService;
        this.boxInventoryService = boxInventoryService;
        this.feeDocumentService = feeDocumentService;
        this.warehouseRepository = warehouseRepository;
    }

    @Transactional(readOnly = true)
    public List<PutawayOrder> listPutawayOrders(Long tenantId, Long inboundOrderId) {
        // 矩阵四批 C 组实测修复：入库单不存在/他租户此前静默回空列，冒充「尚无上架单」；
        // 先校验单据存在明示 404，既有单无上架单仍如实回空列。
        orderRepository.findByTenantIdAndId(tenantId, inboundOrderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + inboundOrderId));
        return putawayOrderRepository.findByTenantIdAndInboundOrderId(tenantId, inboundOrderId);
    }

    /** 按仓上架单列表行（契约 WMS v1.0.28）：上架单本体 + 入库单号/客户回填。 */
    public record PutawayOrderListView(PutawayOrder putawayOrder, String inboundDocNo,
                                       Long customerId) {
    }

    /**
     * WMS 按仓上架单列表（frontend/README §107 登记销项）：经入库单定界
     * 当前仓库（此前前端由入库单逐单派生），status 可选筛选，id 降序；
     * 入库单号/客户批量回填不逐单查询。
     */
    @Transactional(readOnly = true)
    public List<PutawayOrderListView> listByWarehouse(Long tenantId, Long warehouseId,
                                                      PutawayOrder.Status status) {
        List<PutawayOrder> orders = putawayOrderRepository.listByWarehouse(tenantId, warehouseId, status);
        if (orders.isEmpty()) {
            return List.of();
        }
        java.util.Map<Long, InboundOrder> inboundById = new java.util.HashMap<>();
        for (InboundOrder o : orderRepository.findAllById(
                orders.stream().map(PutawayOrder::getInboundOrderId).distinct().toList())) {
            inboundById.put(o.getId(), o);
        }
        return orders.stream().map(p -> {
            InboundOrder inbound = inboundById.get(p.getInboundOrderId());
            return new PutawayOrderListView(p,
                    inbound == null ? null : inbound.getDocNo(),
                    inbound == null ? null : inbound.getCustomerId());
        }).toList();
    }

    @Transactional(readOnly = true)
    public List<PutawayLine> listLines(Long tenantId, Long putawayOrderId) {
        // 矩阵四批 C 组实测修复：上架单不存在/他租户此前静默回空列，冒充「无行」；
        // 先校验单据存在明示 404。
        putawayOrderRepository.findByTenantIdAndId(tenantId, putawayOrderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "上架单不存在: " + putawayOrderId));
        return putawayLineRepository.findByTenantIdAndPutawayOrderId(tenantId, putawayOrderId);
    }

    @Transactional
    public PutawayOrder completeLine(Long tenantId, Long putawayOrderId, Long lineId, Long locationId, int qty,
                                     String operator) {
        // 深挖十轮：上架单行锁——PDA 双扫/并发双完成恰一入账
        PutawayOrder po = putawayOrderRepository.findByTenantIdAndIdLocked(tenantId, putawayOrderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "上架单不存在: " + putawayOrderId));
        if (qty < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "上架数量不可为负: " + qty);
        }
        // 幂等：已完成的上架单重复触发（含 qty=0 的再次完成）直接返回，不重复入账、不重复生成费用单。
        if (po.getStatus() == PutawayOrder.Status.COMPLETED || qty == 0) {
            return po;
        }
        PutawayLine line = putawayLineRepository.findByTenantIdAndId(tenantId, lineId)
                .filter(l -> l.getPutawayOrderId().equals(putawayOrderId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "上架单行不存在: " + lineId));
        if (line.getDoneQty() + qty > line.getPlannedQty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "上架数量超过计划: 计划 " + line.getPlannedQty() + "，已上架 " + line.getDoneQty());
        }
        InboundOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, po.getInboundOrderId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "入库单不存在: " + po.getInboundOrderId()));
        LocalDate batchDate = warehouseToday(tenantId, order.getWarehouseId());
        if (line.isAsBox()) {
            int perBox = line.getQtyPerBox() == null ? 0 : line.getQtyPerBox();
            if (perBox <= 0 || qty % perBox != 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "箱库存上架必须按整箱推进（每箱 " + perBox + " 件）");
            }
            boxInventoryService.putawayBox(tenantId, new BoxInventoryService.PutawayBoxCommand(
                    order.getCustomerId(), order.getWarehouseId(), line.getProductId(), locationId,
                    line.getBoxBarcode(), qty / perBox, perBox, po.getDocNo()), operator);
        } else {
            inventoryService.putaway(tenantId, new InventoryService.PutawayCommand(
                    order.getCustomerId(), order.getWarehouseId(), line.getProductId(), locationId,
                    batchDate, null, Inventory.Quality.POSITIVE, qty, "PUTAWAY", po.getDocNo()), operator);
        }
        line.setDoneQty(line.getDoneQty() + qty);
        line.setLocationId(locationId);
        line.setUpdatedBy(operator);
        putawayLineRepository.save(line);
        syncInboundLinePutawayQty(tenantId, order, line.getProductId(), qty, operator);

        List<PutawayLine> lines = putawayLineRepository.findByTenantIdAndPutawayOrderId(tenantId, putawayOrderId);
        boolean poDone = lines.stream().allMatch(l -> l.getDoneQty() >= l.getPlannedQty());
        po.setStatus(poDone ? PutawayOrder.Status.COMPLETED : PutawayOrder.Status.IN_PROGRESS);
        po.setUpdatedBy(operator);
        putawayOrderRepository.save(po);
        if (poDone) {
            onPutawayOrderCompleted(tenantId, order, po, operator);
        } else if (!po.isTopup() && order.getStatus() == InboundOrder.Status.RECEIVED) {
            order.setStatus(InboundOrder.Status.PUTAWAY_IN_PROGRESS);
            order.setUpdatedBy(operator);
            orderRepository.save(order);
        }
        return po;
    }

    private void onPutawayOrderCompleted(Long tenantId, InboundOrder order, PutawayOrder po, String operator) {
        if (po.isTopup()) {
            // 补充费用单（基数=补收件数）在此生成；少收差异已在补收收货达预报时闭环
            // （InboundService.receiveTopup），closeShortageIfFulfilled 仅作兜底。
            List<PutawayLine> lines = putawayLineRepository.findByTenantIdAndPutawayOrderId(tenantId, po.getId());
            for (PutawayLine pl : lines) {
                feeDocumentService.generateForTopup(tenantId, order, pl.getProductId(), pl.getPlannedQty(),
                        po.getDocNo(), operator);
                closeShortageIfFulfilled(tenantId, order, pl.getProductId(), operator);
            }
            return;
        }
        List<PutawayOrder> all = putawayOrderRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId());
        boolean allDone = all.stream()
                .filter(p -> !p.isTopup())
                .allMatch(p -> p.getStatus() == PutawayOrder.Status.COMPLETED);
        if (!allDone && order.getStatus() == InboundOrder.Status.RECEIVED) {
            // 分箱场景：一箱上架完成、其余未完 → 整单进入上架中（TC-WP04-005）
            order.setStatus(InboundOrder.Status.PUTAWAY_IN_PROGRESS);
            order.setUpdatedBy(operator);
            orderRepository.save(order);
        }
        if (allDone && order.getStatus() != InboundOrder.Status.COMPLETED) {
            order.setStatus(InboundOrder.Status.COMPLETED);
            order.setUpdatedBy(operator);
            orderRepository.save(order);
            List<InboundLine> lines = lineRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId());
            feeDocumentService.generateForInbound(tenantId, order, lines, operator);
        }
    }

    private void closeShortageIfFulfilled(Long tenantId, InboundOrder order, Long productId, String operator) {
        lineRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId()).stream()
                .filter(l -> l.getProductId().equals(productId))
                .forEach(line -> {
                    if (line.getReceivedQty() >= line.getForecastQty()) {
                        discrepancyRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId()).stream()
                                .filter(d -> d.getInboundLineId().equals(line.getId())
                                        && d.getType() == InboundDiscrepancy.Type.SHORTAGE
                                        && d.getStatus() != InboundDiscrepancy.Status.TOPUP_RECEIVED)
                                .forEach(d -> {
                                    d.setReceivedQty(line.getReceivedQty());
                                    d.setStatus(InboundDiscrepancy.Status.TOPUP_RECEIVED);
                                    d.setUpdatedBy(operator);
                                    discrepancyRepository.save(d);
                                });
                    }
                });
    }

    /** 同步入库行的已上架数（在途口径的「已收货未上架」由此计算）。 */
    private void syncInboundLinePutawayQty(Long tenantId, InboundOrder order, Long productId, int qty,
                                           String operator) {
        lineRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId()).stream()
                .filter(l -> l.getProductId().equals(productId))
                .findFirst()
                .ifPresent(line -> {
                    line.setPutawayQty(line.getPutawayQty() + qty);
                    line.setUpdatedBy(operator);
                    lineRepository.save(line);
                });
    }

    private LocalDate warehouseToday(Long tenantId, Long warehouseId) {
        Warehouse warehouse = warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        return LocalDate.now(ZoneId.of(warehouse.getTimezone()));
    }
}
