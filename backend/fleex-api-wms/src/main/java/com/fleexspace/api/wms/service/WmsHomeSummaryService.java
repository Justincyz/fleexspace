package com.fleexspace.api.wms.service;

import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.domain.RelabelWorkRecord;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import com.fleexspace.inbound.repo.RelabelWorkRecordRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.outbound.domain.InterceptionRequest;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.InterceptionRequestRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * WMS 首页汇总读面（WP-10 盘点 #2/#3/#5，规格 §6.1/§9.2）。
 *
 * <p>范围 = 当前仓库（与首页当前仓库卡一致），响应 {@code scope=WAREHOUSE}
 * + warehouseId 明示。队列状态集合后端单点定义（由既有状态机推导）：
 * 待收货 = 入库单 SUBMITTED（已预报待收）+ RECEIVING（收货中未收完）；
 * 待上架 = 上架单 PENDING + IN_PROGRESS（经入库单定界仓库）；
 * 待出库 = 出库单 WMS 状态 PENDING/PICKING/PENDING_REVIEW/PENDING_OUTBOUND
 * （已锁定待拣货至待出库的在途工作集，与 processing-queue 同义，
 * ABNORMAL_HOLD 异常挂起不计入待出库、另行可见）；
 * 截单待处理 = 截单申请 REQUESTED；换标待处理 = PENDING/TO_PICK/PROCESSING。
 * 口径名随响应下发：可用 SKU = 有可用库存的 SKU 数；在库总数不含在途。
 */
@Service
public class WmsHomeSummaryService {

    public record HomeSummary(
            String scope, Long warehouseId,
            long availableSkuCount, String availableSkuCaliber,
            long stockInWarehouseTotal, String stockInWarehouseCaliber,
            long pendingReceivingCount,
            long pendingPutawayCount,
            long pendingOutboundCount,
            long pendingInterceptionCount,
            long pendingRelabelCount) {
    }

    private final InventoryRepository inventoryRepository;
    private final InboundOrderRepository inboundOrderRepository;
    private final PutawayOrderRepository putawayOrderRepository;
    private final RelabelWorkRecordRepository relabelWorkRecordRepository;
    private final OutboundOrderRepository outboundOrderRepository;
    private final InterceptionRequestRepository interceptionRequestRepository;

    public WmsHomeSummaryService(InventoryRepository inventoryRepository,
                                 InboundOrderRepository inboundOrderRepository,
                                 PutawayOrderRepository putawayOrderRepository,
                                 RelabelWorkRecordRepository relabelWorkRecordRepository,
                                 OutboundOrderRepository outboundOrderRepository,
                                 InterceptionRequestRepository interceptionRequestRepository) {
        this.inventoryRepository = inventoryRepository;
        this.inboundOrderRepository = inboundOrderRepository;
        this.putawayOrderRepository = putawayOrderRepository;
        this.relabelWorkRecordRepository = relabelWorkRecordRepository;
        this.outboundOrderRepository = outboundOrderRepository;
        this.interceptionRequestRepository = interceptionRequestRepository;
    }

    @Transactional(readOnly = true)
    public HomeSummary summary(Long tenantId, Long warehouseId) {
        return new HomeSummary(
                "WAREHOUSE", warehouseId,
                inventoryRepository.productIdsWithAvailableStock(tenantId, warehouseId).size(),
                "有可用库存的SKU数（当前仓库）",
                inventoryRepository.sumQtyTotal(tenantId, warehouseId),
                "在库总数（不含在途，当前仓库）",
                inboundOrderRepository.countByTenantIdAndWarehouseIdAndStatusIn(
                        tenantId, warehouseId,
                        List.of(InboundOrder.Status.SUBMITTED, InboundOrder.Status.RECEIVING)),
                putawayOrderRepository.countPendingByWarehouse(
                        tenantId, warehouseId,
                        List.of(PutawayOrder.Status.PENDING, PutawayOrder.Status.IN_PROGRESS)),
                outboundOrderRepository.countByTenantIdAndWarehouseIdAndWmsStatusIn(
                        tenantId, warehouseId,
                        List.of(OutboundOrder.WmsStatus.PENDING, OutboundOrder.WmsStatus.PICKING,
                                OutboundOrder.WmsStatus.PENDING_REVIEW,
                                OutboundOrder.WmsStatus.PENDING_OUTBOUND)),
                interceptionRequestRepository.countByTenantIdAndWarehouseIdAndStatus(
                        tenantId, warehouseId, InterceptionRequest.Status.REQUESTED),
                relabelWorkRecordRepository.countByTenantIdAndWarehouseIdAndStatusIn(
                        tenantId, warehouseId,
                        List.of(RelabelWorkRecord.Status.PENDING, RelabelWorkRecord.Status.TO_PICK,
                                RelabelWorkRecord.Status.PROCESSING)));
    }
}
