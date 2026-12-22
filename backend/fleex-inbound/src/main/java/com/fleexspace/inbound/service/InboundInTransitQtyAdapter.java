package com.fleexspace.inbound.service;

import com.fleexspace.inventory.service.InTransitQtyPort;
import org.springframework.stereotype.Service;

import java.util.Collection;

/**
 * 在途数量接缝的入库域实现（D-53-01）：库存域经 {@link InTransitQtyPort}
 * 消费单据口径在途量，本适配器转发 {@link InboundQueryService}
 * （状态集与逐行超收钳制单源），不另立口径。
 */
@Service
public class InboundInTransitQtyAdapter implements InTransitQtyPort {

    private final InboundQueryService queryService;

    public InboundInTransitQtyAdapter(InboundQueryService queryService) {
        this.queryService = queryService;
    }

    @Override
    public long inTransitQtyForCustomer(Long tenantId, Long customerId, Collection<Long> warehouseIds) {
        return queryService.inTransitQtyForCustomer(tenantId, customerId, warehouseIds);
    }

    @Override
    public long inTransitQty(Long tenantId, Long customerId, Long warehouseId, Long productId) {
        return queryService.inTransitQty(tenantId, customerId, warehouseId, productId);
    }

    @Override
    public java.util.Map<WarehouseProduct, Long> inTransitByWarehouseProduct(
            Long tenantId, Long customerId, Collection<Long> warehouseIds) {
        return queryService.inTransitByWarehouseProduct(tenantId, customerId, warehouseIds);
    }
}
