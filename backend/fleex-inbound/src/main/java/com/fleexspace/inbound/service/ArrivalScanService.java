package com.fleexspace.inbound.service;

import com.fleexspace.inbound.domain.InboundBox;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.InboundBoxRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * WMS 到仓扫描（TC-WP04-006/014）：按 跟踪号 → 入库单号 → 箱唛 顺序匹配入库单；
 * 命中退件跟踪号则同时完成退件的收货登记事件（F3：到仓状态在此刻翻转）；
 * 全部未命中 → 未预报包裹，引导建认领单（canCreateClaim）。
 */
@Service
public class ArrivalScanService {

    public enum MatchType { TRACKING_NO, INBOUND_NO, BOX_MARK, RETURN_TRACKING, NONE }

    public record ScanResult(boolean found, MatchType matchType, Long inboundOrderId, Long returnOrderId,
                             boolean canCreateClaim) {
        static ScanResult inbound(InboundOrder order, MatchType type) {
            return new ScanResult(true, type, order.getId(), null, false);
        }

        static ScanResult returned(ReturnOrder order) {
            return new ScanResult(true, MatchType.RETURN_TRACKING, null, order.getId(), false);
        }

        static ScanResult unknown() {
            return new ScanResult(false, MatchType.NONE, null, null, true);
        }
    }

    private final InboundOrderRepository orderRepository;
    private final InboundBoxRepository boxRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final ReturnService returnService;

    public ArrivalScanService(InboundOrderRepository orderRepository, InboundBoxRepository boxRepository,
                              ReturnOrderRepository returnOrderRepository, ReturnService returnService) {
        this.orderRepository = orderRepository;
        this.boxRepository = boxRepository;
        this.returnOrderRepository = returnOrderRepository;
        this.returnService = returnService;
    }

    @Transactional
    public ScanResult scan(Long tenantId, Long warehouseId, String barcode, String operator) {
        List<InboundOrder> byTracking = orderRepository.findByTenantIdAndWarehouseIdAndTrackingNo(
                tenantId, warehouseId, barcode);
        if (!byTracking.isEmpty()) {
            return ScanResult.inbound(byTracking.get(0), MatchType.TRACKING_NO);
        }
        var byDocNo = orderRepository.findByTenantIdAndDocNo(tenantId, barcode)
                .filter(o -> o.getWarehouseId().equals(warehouseId));
        if (byDocNo.isPresent()) {
            return ScanResult.inbound(byDocNo.get(), MatchType.INBOUND_NO);
        }
        for (InboundBox box : boxRepository.findByTenantIdAndBoxMarkNo(tenantId, barcode)) {
            var order = orderRepository.findByTenantIdAndId(tenantId, box.getInboundOrderId());
            if (order.isPresent() && order.get().getWarehouseId().equals(warehouseId)) {
                return ScanResult.inbound(order.get(), MatchType.BOX_MARK);
            }
        }
        List<ReturnOrder> returns = returnOrderRepository.findByTenantIdAndWarehouseIdAndTrackingNo(
                tenantId, warehouseId, barcode);
        if (!returns.isEmpty()) {
            ReturnOrder ro = returns.get(0);
            if (ro.getArrivalStatus() == ReturnOrder.ArrivalStatus.NOT_ARRIVED) {
                returnService.registerArrival(tenantId, ro.getId(), operator);
            }
            return ScanResult.returned(ro);
        }
        return ScanResult.unknown();
    }
}
