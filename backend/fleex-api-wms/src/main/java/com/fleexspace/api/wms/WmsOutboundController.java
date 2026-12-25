package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.outbound.domain.InterceptionRequest;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.domain.WavePickLine;
import com.fleexspace.outbound.domain.WaveRule;
import com.fleexspace.outbound.service.InterceptionService;
import com.fleexspace.outbound.service.OutboundExceptionService;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.outbound.service.WaveService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * WMS：出库作业面（WP-05/WP-06 服务层，WP-10 契约轮次落 REST）——待处理队列、波次（规则/手动）、
 * 拣货、复核（扫码 + 手工录入双通道，复刻修正：领星无手工兜底）、称重打包、出库、截单处理、异常处置。
 * 截单硬排除口径在服务层：规则波次/手动波次/复核/出库四路均排除截单处理中订单（批次 B 错发风险修正）。
 */
@RestController
@RequestMapping("/api/wms")
public class WmsOutboundController {

    private final OutboundService outboundService;
    private final WaveService waveService;
    private final ReviewService reviewService;
    private final InterceptionService interceptionService;
    private final OutboundExceptionService exceptionService;
    private final WmsActorResolver actorResolver;

    public WmsOutboundController(OutboundService outboundService, WaveService waveService,
                                 ReviewService reviewService, InterceptionService interceptionService,
                                 OutboundExceptionService exceptionService, WmsActorResolver actorResolver) {
        this.outboundService = outboundService;
        this.waveService = waveService;
        this.reviewService = reviewService;
        this.interceptionService = interceptionService;
        this.exceptionService = exceptionService;
        this.actorResolver = actorResolver;
    }

    // ---------------------------------------------------------- 队列与订单

    /**
     * 出库单列表（按仓全量台账，契约 WMS v1.0.3 新增）：与入库单列表同构
     * （warehouseId + 可选 status 按 WMS 状态筛选）；已出库页签取 status=SHIPPED。
     * 不并入 processing-queue——队列是在途工作集语义，终态单不入队。
     */
    @GetMapping("/outbound-orders")
    public ApiResponse<List<OutboundService.WmsOrderView>> listOrders(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                      @RequestParam Long warehouseId,
                                                                      @RequestParam(required = false) OutboundOrder.WmsStatus status) {
        return ApiResponse.ok(outboundService.listWmsOrders(tenantId, warehouseId, status));
    }

    @GetMapping("/outbound-orders/processing-queue")
    public ApiResponse<List<OutboundService.WmsOrderView>> processingQueue(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                           @RequestParam Long warehouseId) {
        return ApiResponse.ok(outboundService.wmsProcessingQueue(tenantId, warehouseId));
    }

    /**
     * 出库单行级详情（契约 WMS v1.0.4 变更）：在原 WMS 视图（单头 + 客户停用标记）之外补
     * 明细行与包裹行；数据范围与列表同口径（仓库维度）：warehouseId 必填，单据不属该仓按 404 处理。
     */
    @GetMapping("/outbound-orders/{id}")
    public ApiResponse<OutboundService.WmsOrderDetailView> getOrder(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                    @PathVariable Long id,
                                                                    @RequestParam Long warehouseId) {
        return ApiResponse.ok(outboundService.getWmsDetail(tenantId, warehouseId, id));
    }

    // ---------------------------------------------------------- 波次

    public record CreateWaveRuleRequest(@NotBlank(message = "波次规则名称不能为空") String name, @NotNull(message = "仓库不能为空") Long warehouseId, int maxOrdersPerWave,
                                        boolean allowPartialWave) {
    }

    @PostMapping("/wave-rules")
    public ApiResponse<WaveRule> createWaveRule(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @Valid @RequestBody CreateWaveRuleRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(waveService.createRule(tenantId, req.name(), req.warehouseId(),
                req.maxOrdersPerWave(), req.allowPartialWave(), operator));
    }

    /**
     * 波次列表（契约 WMS v1.0.28 新增，frontend/README §108 登记销项）：
     * 按仓全量台账含空波次（此前前端由出库单行派生、空波次不可见），
     * status 可选筛选，行带 orderCount 波内订单数，id 降序。
     */
    @GetMapping("/waves")
    public ApiResponse<List<WaveService.WaveListView>> listWaves(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                 @RequestParam Long warehouseId,
                                                                 @RequestParam(required = false) WaveOrder.Status status) {
        return ApiResponse.ok(waveService.listWaves(tenantId, warehouseId, status));
    }

    @PostMapping("/waves/manual")
    public ApiResponse<WaveOrder> createManualWave(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @Valid @RequestBody List<Long> orderIds) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(waveService.createManualWave(tenantId, orderIds, operator));
    }

    @PostMapping("/wave-rules/{ruleId}/generate")
    public ApiResponse<WaveOrder> generateRuleWave(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @PathVariable Long ruleId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(waveService.generateRuleWave(tenantId, ruleId, operator));
    }

    @GetMapping("/waves/{id}")
    public ApiResponse<WaveOrder> getWave(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(waveService.getWave(tenantId, id));
    }

    @GetMapping("/waves/{id}/pick-list")
    public ApiResponse<List<WavePickLine>> pickList(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @PathVariable Long id,
                                                    @RequestParam WavePickLine.ViewType viewType) {
        return ApiResponse.ok(waveService.pickList(tenantId, id, viewType));
    }

    @PostMapping("/waves/{id}/complete-picking")
    public ApiResponse<WaveOrder> completePicking(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(waveService.completePicking(tenantId, id, operator));
    }

    @PostMapping("/waves/mark-abnormal")
    public ApiResponse<OutboundOrder> markAbnormalInWave(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @RequestHeader(value = "Authorization", required = false) String authorization,
                                                         @RequestParam Long orderId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(waveService.markAbnormalInWave(tenantId, orderId, operator));
    }

    @PostMapping("/waves/remove-abnormal")
    public ApiResponse<OutboundOrder> removeAbnormal(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestHeader(value = "Authorization", required = false) String authorization,
                                                     @RequestParam Long orderId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(waveService.removeAbnormal(tenantId, orderId, operator));
    }

    // ---------------------------------------------------------- 复核 / 称重打包 / 出库

    public record ScanItemRequest(@NotBlank(message = "条码不能为空") String code, ReviewService.EntryChannel channel) {
    }

    @PostMapping("/outbound-orders/{id}/review-scan")
    public ApiResponse<OutboundOrder> reviewScan(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                                 @Valid @RequestBody ScanItemRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(reviewService.scanItem(tenantId, id, req.code(),
                req.channel() == null ? ReviewService.EntryChannel.SCAN : req.channel(), operator));
    }

    @PostMapping("/outbound-orders/{id}/inspect")
    public ApiResponse<OutboundOrder> inspect(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(reviewService.inspectOrder(tenantId, id, operator));
    }

    public record WeighRequest(@NotNull(message = "实际重量不能为空") BigDecimal actualWeightKg) {
    }

    @PostMapping("/outbound-orders/{id}/weigh")
    public ApiResponse<OutboundOrder> weigh(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                            @Valid @RequestBody WeighRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(outboundService.weigh(tenantId, id, req.actualWeightKg(), operator));
    }

    public record ParcelRequest(@NotNull(message = "包裹重量不能为空") BigDecimal weightKg, BigDecimal lengthCm, BigDecimal widthCm,
                                BigDecimal heightCm, String trackingNo) {
    }

    @PostMapping("/outbound-orders/{id}/pack")
    public ApiResponse<List<OutboundParcel>> pack(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                                  @Valid @RequestBody List<ParcelRequest> parcels) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        List<OutboundService.ParcelSpec> specs = parcels == null ? List.of() : parcels.stream()
                .map(p -> new OutboundService.ParcelSpec(p.weightKg(), p.lengthCm(), p.widthCm(), p.heightCm(),
                        p.trackingNo()))
                .toList();
        return ApiResponse.ok(outboundService.pack(tenantId, id, specs, operator));
    }

    @PostMapping("/outbound-orders/{id}/parcels/{parcelNo}/remove")
    public ApiResponse<OutboundParcel> removeParcel(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @RequestHeader(value = "Authorization", required = false) String authorization,
                                                    @PathVariable Long id, @PathVariable int parcelNo) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(outboundService.removeParcel(tenantId, id, parcelNo, operator));
    }

    @PostMapping("/outbound-orders/{id}/complete")
    public ApiResponse<OutboundOrder> completeOutbound(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @RequestHeader(value = "Authorization", required = false) String authorization,
                                                       @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(outboundService.completeOutbound(tenantId, id, operator));
    }

    @PostMapping("/outbound-orders/{id}/quick-complete")
    public ApiResponse<OutboundOrder> quickOutbound(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @RequestHeader(value = "Authorization", required = false) String authorization,
                                                    @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(outboundService.quickOutbound(tenantId, id, operator));
    }

    // ---------------------------------------------------------- 截单

    @PostMapping("/outbound-orders/{id}/request-interception")
    public ApiResponse<InterceptionRequest> requestInterception(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                @PathVariable Long id,
                                                                @RequestParam String reason) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(interceptionService.requestInterception(tenantId, id, reason, operator));
    }

    @GetMapping("/interceptions/queue")
    public ApiResponse<List<InterceptionRequest>> interceptionQueue(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                    @RequestParam Long warehouseId) {
        return ApiResponse.ok(interceptionService.wmsInterceptionQueue(tenantId, warehouseId));
    }

    @PostMapping("/interceptions/{requestId}/confirm")
    public ApiResponse<InterceptionRequest> confirmInterception(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                @PathVariable Long requestId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(interceptionService.confirmInterception(tenantId, requestId, operator));
    }

    @PostMapping("/interceptions/{requestId}/reject")
    public ApiResponse<InterceptionRequest> rejectInterception(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @RequestHeader(value = "Authorization", required = false) String authorization,
                                                               @PathVariable Long requestId,
                                                               @RequestParam String rejectReason) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(interceptionService.rejectInterception(tenantId, requestId, rejectReason,
                operator));
    }

    @GetMapping("/interceptions/{requestId}/return-to-stock")
    public ApiResponse<InterceptionService.ReturnToStockView> returnToStock(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long requestId) {
        return ApiResponse.ok(interceptionService.returnToStockOf(tenantId, requestId));
    }

    // ---------------------------------------------------------- 异常处置

    @PostMapping("/outbound-orders/{id}/confirm-abnormal")
    public ApiResponse<OutboundException> confirmAbnormal(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                          @RequestHeader(value = "Authorization", required = false) String authorization,
                                                          @PathVariable Long id, @RequestParam String reason) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(exceptionService.confirmAbnormal(tenantId, id, reason, operator));
    }

    public record DisposeRequest(@NotNull(message = "处置方式不能为空") OutboundException.Disposition disposition, String note) {
    }

    @PostMapping("/outbound-exceptions/{exceptionId}/dispose")
    public ApiResponse<OutboundException> dispose(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable Long exceptionId,
                                                  @Valid @RequestBody DisposeRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(exceptionService.dispose(tenantId, exceptionId, req.disposition(), req.note(),
                operator));
    }
}
