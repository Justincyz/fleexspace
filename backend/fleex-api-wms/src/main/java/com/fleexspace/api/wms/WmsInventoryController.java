package com.fleexspace.api.wms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.domain.TransferOrder;
import com.fleexspace.inventory.service.InventoryQueryService;
import com.fleexspace.inventory.service.InventoryService;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * WMS：库存作业面（WP-03 库存内核，WP-10 契约轮次落 REST）——库存查询、移库、盘点。
 * 盘点与锁定关系修正口径（批次 D）在服务层：盘点不被锁定一票否决、盘点中不放行出库冲突由内核校验。
 */
@RestController
@RequestMapping("/api/wms/inventory")
public class WmsInventoryController {

    private final InventoryQueryService queryService;
    private final InventoryService inventoryService;

    public WmsInventoryController(InventoryQueryService queryService, InventoryService inventoryService) {
        this.queryService = queryService;
        this.inventoryService = inventoryService;
    }

    @GetMapping("/stock")
    public ApiResponse<InventoryQueryService.StockSummary> stockOf(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                   @RequestParam Long customerId,
                                                                   @RequestParam Long warehouseId,
                                                                   @RequestParam Long productId) {
        return ApiResponse.ok(queryService.stockOf(tenantId, customerId, warehouseId, productId));
    }

    public record CreateTransferRequest(@NotNull Long fromInventoryId, @NotNull Long toLocationId, int qty,
                                        String docNo) {
    }

    @PostMapping("/transfers")
    public ApiResponse<TransferOrder> createTransfer(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestBody CreateTransferRequest req) {
        return ApiResponse.ok(inventoryService.createTransfer(tenantId, req.fromInventoryId(), req.toLocationId(),
                req.qty(), req.docNo(), "wms-operator"));
    }

    @PostMapping("/transfers/{id}/complete")
    public ApiResponse<TransferOrder> completeTransfer(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @PathVariable Long id) {
        return ApiResponse.ok(inventoryService.completeTransfer(tenantId, id, "wms-operator"));
    }

    public record StartStocktakeRequest(@NotNull Long customerId, @NotNull Long warehouseId,
                                        @NotNull StocktakeOrder.ScopeType scopeType, Long productId,
                                        Long locationId) {
    }

    @PostMapping("/stocktakes")
    public ApiResponse<StocktakeOrder> startStocktake(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                      @RequestBody StartStocktakeRequest req) {
        return ApiResponse.ok(inventoryService.startStocktake(tenantId, req.customerId(), req.warehouseId(),
                req.scopeType(), req.productId(), req.locationId(), "wms-operator"));
    }

    @PostMapping("/stocktakes/{id}/submit")
    public ApiResponse<StocktakeOrder> submitStocktake(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @PathVariable Long id,
                                                       @RequestBody Map<Long, Integer> countedByInventoryId) {
        return ApiResponse.ok(inventoryService.submitStocktake(tenantId, id, countedByInventoryId, "wms-operator"));
    }

    @PostMapping("/stocktakes/{id}/cancel")
    public ApiResponse<StocktakeOrder> cancelStocktake(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @PathVariable Long id) {
        return ApiResponse.ok(inventoryService.cancelStocktake(tenantId, id, "wms-operator"));
    }
}
