package com.fleexspace.inventory.service;

import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.service.ProductReferenceChecker;
import org.springframework.stereotype.Component;

/**
 * 产品引用判定（TC-WP02-003）：产品只要有库存账本行即视为被引用——
 * 删除会抹掉库存历史，故被引用产品禁止删除、仅可废弃。
 */
@Component
public class InventoryProductReferenceChecker implements ProductReferenceChecker {

    private final InventoryRepository inventoryRepository;

    public InventoryProductReferenceChecker(InventoryRepository inventoryRepository) {
        this.inventoryRepository = inventoryRepository;
    }

    @Override
    public boolean isReferenced(Long tenantId, Long productId) {
        return inventoryRepository.existsByTenantIdAndProductId(tenantId, productId);
    }
}
