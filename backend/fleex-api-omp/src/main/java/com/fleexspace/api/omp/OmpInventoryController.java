package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.BoxInventory;
import com.fleexspace.inbound.service.BoxInventoryService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMP：库存监管查询（WP-03 库存内核，WP-10 契约轮次落 REST）。
 * 总库存 = 可用 + 锁定（不含在途）口径由 InventoryQueryService 统一给出，三端同源。
 */
@RestController
@RequestMapping("/api/omp/inventory")
public class OmpInventoryController {

    private final InventoryQueryService queryService;
    private final BoxInventoryService boxInventoryService;

    public OmpInventoryController(InventoryQueryService queryService,
                                  BoxInventoryService boxInventoryService) {
        this.queryService = queryService;
        this.boxInventoryService = boxInventoryService;
    }

    @GetMapping("/stock")
    public ApiResponse<InventoryQueryService.StockSummary> stockOf(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                   @RequestParam Long customerId,
                                                                   @RequestParam Long warehouseId,
                                                                   @RequestParam Long productId) {
        return ApiResponse.ok(queryService.stockOf(tenantId, customerId, warehouseId, productId));
    }

    /**
     * 全局库存 · 箱库存（OMP-12.2，盘点 A19）：与 WMS 箱库存查询同源同口径
     * （只回尚有箱数行），OMP 只读监管、不带拆箱动作（作业在 WMS）。
     */
    @GetMapping("/boxes")
    public ApiResponse<List<BoxInventory>> boxes(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @RequestParam Long customerId,
                                                 @RequestParam Long warehouseId,
                                                 @RequestParam Long productId) {
        return ApiResponse.ok(boxInventoryService.listAvailable(tenantId, customerId, warehouseId, productId));
    }

    /**
     * 全局库存 · 退货库存（OMP-12.3，盘点 A19）：次品账本行（尚有存量），
     * 与产品库存汇总 defective* 三列同源；只读监管。
     */
    @GetMapping("/returns")
    public ApiResponse<List<Inventory>> returns(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestParam Long customerId,
                                                @RequestParam Long warehouseId,
                                                @RequestParam Long productId) {
        return ApiResponse.ok(queryService.returnStock(tenantId, customerId, warehouseId, productId));
    }

    @GetMapping("/replay-total")
    public ApiResponse<Long> replayTotal(@RequestHeader("X-Tenant-Id") Long tenantId,
                                         @RequestParam Long inventoryId) {
        return ApiResponse.ok(queryService.replayTotal(tenantId, inventoryId));
    }
}
