package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.outbound.domain.TransshipmentOrder;
import com.fleexspace.outbound.service.TransshipmentService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * WMS：转运单作业面（WP-05 服务层 TransshipmentService，转运单 REST 端点补齐包落 REST，契约 WMS v1.0.9）。
 * 列表/详情为仓库维度：warehouseId 必填，详情单据不属该仓按 404 处理（与出库单行级详情同口径）。
 * 逐箱收货：一次至少收 1 箱（0 箱 400）；按行出库/关单：★未收齐禁止出库关单——
 * 任一行未收齐即 409 ILLEGAL_STATE_TRANSITION，服务层原文文案透出，拦截事实落 SHIP_BLOCKED 留痕
 * （独立事务，不随拦截回滚消失），单据保持待收、未收箱保留收货入口。
 * 全部行出库后单据关单（SHIPPED），中间态 PARTIALLY_SHIPPED（部分转运）。
 */
@RestController
@RequestMapping("/api/wms/transshipment-orders")
public class WmsTransshipmentController {

    private final TransshipmentService transshipmentService;
    private final WmsActorResolver actorResolver;

    public WmsTransshipmentController(TransshipmentService transshipmentService, WmsActorResolver actorResolver) {
        this.transshipmentService = transshipmentService;
        this.actorResolver = actorResolver;
    }

    @GetMapping
    public ApiResponse<List<TransshipmentOrder>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                      @RequestParam Long warehouseId,
                                                      @RequestParam(required = false) TransshipmentOrder.Status status) {
        return ApiResponse.ok(transshipmentService.listForWarehouse(tenantId, warehouseId, status));
    }

    @GetMapping("/{id}")
    public ApiResponse<TransshipmentService.TransshipmentView> get(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                   @PathVariable Long id,
                                                                   @RequestParam Long warehouseId) {
        return ApiResponse.ok(transshipmentService.getViewForWarehouse(tenantId, warehouseId, id));
    }

    public record ReceiveBoxesRequest(int boxCount) {
    }

    @PostMapping("/{id}/lines/{lineId}/receive-boxes")
    public ApiResponse<TransshipmentOrder> receiveBoxes(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                        @RequestHeader(value = "Authorization", required = false) String authorization,
                                                        @PathVariable Long id, @PathVariable Long lineId,
                                                        @Valid @RequestBody ReceiveBoxesRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(transshipmentService.receiveBoxesInOrder(tenantId, id, lineId,
                req.boxCount(), operator));
    }

    public record ShipLineRequest(Integer relabelQty) {
    }

    @PostMapping("/{id}/lines/{lineId}/ship-line")
    public ApiResponse<TransshipmentOrder> shipLine(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @RequestHeader(value = "Authorization", required = false) String authorization,
                                                    @PathVariable Long id, @PathVariable Long lineId,
                                                    @Valid @RequestBody(required = false) ShipLineRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        int relabelQty = req == null || req.relabelQty() == null ? 0 : req.relabelQty();
        return ApiResponse.ok(transshipmentService.shipLineInOrder(tenantId, id, lineId,
                relabelQty, operator));
    }
}
