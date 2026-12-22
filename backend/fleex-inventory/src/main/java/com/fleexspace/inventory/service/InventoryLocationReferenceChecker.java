package com.fleexspace.inventory.service;

import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.service.LocationReferenceChecker;
import org.springframework.stereotype.Component;

/**
 * 库位引用判定（D-102-01 同类删除面排查）：库位只要有库存账本行即视为被引用——
 * 删除会孤儿化账本（location_id 无 FK、库存页按库位回读不再呈现），故禁止删除。
 */
@Component
public class InventoryLocationReferenceChecker implements LocationReferenceChecker {

    private final InventoryRepository inventoryRepository;

    public InventoryLocationReferenceChecker(InventoryRepository inventoryRepository) {
        this.inventoryRepository = inventoryRepository;
    }

    @Override
    public boolean isReferenced(Long tenantId, Long locationId) {
        return inventoryRepository.existsByTenantIdAndLocationId(tenantId, locationId);
    }
}
