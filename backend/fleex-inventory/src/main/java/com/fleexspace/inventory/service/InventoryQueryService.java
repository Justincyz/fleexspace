package com.fleexspace.inventory.service;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 库存查询口径（规格 §6.1）：汇总按 客户 × 仓 × 产品 跨库位/批次求和；
 * 恒等式 总 = 可用 + 锁定（不含在途）由账本 CHECK 约束保证，汇总层只做加总不做修正。
 */
@Service
public class InventoryQueryService {

    private final InventoryRepository inventoryRepository;
    private final InventoryTransactionRepository txRepository;

    public InventoryQueryService(InventoryRepository inventoryRepository,
                                 InventoryTransactionRepository txRepository) {
        this.inventoryRepository = inventoryRepository;
        this.txRepository = txRepository;
    }

    /** 库存汇总（total / available / locked / inTransit 四维） */
    public record StockSummary(int total, int available, int locked, int inTransit) {
    }

    @Transactional(readOnly = true)
    public StockSummary stockOf(Long tenantId, Long customerId, Long warehouseId, Long productId) {
        List<Inventory> rows = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(tenantId, customerId, warehouseId, productId);
        int total = 0, available = 0, locked = 0, inTransit = 0;
        for (Inventory row : rows) {
            total += row.getQtyTotal();
            available += row.getQtyAvailable();
            locked += row.getQtyLocked();
            inTransit += row.getQtyInTransit();
        }
        return new StockSummary(total, available, locked, inTransit);
    }

    /** 流水重演：某库存行的流水 delta_total 之和（与账本 qty_total 对账用，F4 同源校验） */
    @Transactional(readOnly = true)
    public long replayTotal(Long tenantId, Long inventoryId) {
        return txRepository.sumDeltaTotal(tenantId, inventoryId);
    }
}
