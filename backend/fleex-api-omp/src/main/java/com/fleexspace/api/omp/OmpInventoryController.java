package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inventory.service.InventoryQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * OMP：库存监管查询（WP-03 库存内核，WP-10 契约轮次落 REST）。
 * 总库存 = 可用 + 锁定（不含在途）口径由 InventoryQueryService 统一给出，三端同源。
 */
@RestController
@RequestMapping("/api/omp/inventory")
public class OmpInventoryController {

    private final InventoryQueryService queryService;

    public OmpInventoryController(InventoryQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping("/stock")
    public ApiResponse<InventoryQueryService.StockSummary> stockOf(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                   @RequestParam Long customerId,
                                                                   @RequestParam Long warehouseId,
                                                                   @RequestParam Long productId) {
        return ApiResponse.ok(queryService.stockOf(tenantId, customerId, warehouseId, productId));
    }

    @GetMapping("/replay-total")
    public ApiResponse<Long> replayTotal(@RequestHeader("X-Tenant-Id") Long tenantId,
                                         @RequestParam Long inventoryId) {
        return ApiResponse.ok(queryService.replayTotal(tenantId, inventoryId));
    }
}
