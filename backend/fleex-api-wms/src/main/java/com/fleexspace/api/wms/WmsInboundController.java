package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.InboundBox;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.InboundWarehouseSettings;
import com.fleexspace.inbound.domain.PutawayLine;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.service.ArrivalScanService;
import com.fleexspace.inbound.service.ClaimQueryService;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.inbound.service.InboundQueryService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.InboundSettingsService;
import com.fleexspace.inbound.service.NewProductMaintenanceService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inbound.service.ReturnQueryService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.inbound.service.TransshipmentGuardService;
import com.fleexspace.masterdata.domain.Product;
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
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * WMS：入库作业面（WP-04 服务层，WP-10 契约轮次落 REST）——到仓扫描、收货/逐箱收货/结束收货、
 * 上架、新品维护队列、认领建单与转单、退件清点与处理、销毁申请。
 * 销毁修正口径（批次 D）：申请→审批→留痕，禁止一键无痕销毁，审批动作在本控制器 approve/reject。
 * WP-04 缺口补齐（契约 WMS v1.0.10）：仓库入库设置（超收开关读写，InboundSettingsService 此前
 * 无控制器）与转运按箱出库选箱引导（TransshipmentGuardService.selectBoxFrame 此前无控制器）。
 */
@RestController
@RequestMapping("/api/wms")
@Validated
public class WmsInboundController {

    private final ArrivalScanService arrivalScanService;
    private final InboundService inboundService;
    private final InboundQueryService inboundQueryService;
    private final PutawayService putawayService;
    private final NewProductMaintenanceService newProductService;
    private final ClaimService claimService;
    private final ClaimQueryService claimQueryService;
    private final ReturnService returnService;
    private final ReturnQueryService returnQueryService;
    private final InboundSettingsService inboundSettingsService;
    private final TransshipmentGuardService transshipmentGuardService;
    private final WmsActorResolver actorResolver;

    public WmsInboundController(ArrivalScanService arrivalScanService, InboundService inboundService,
                                InboundQueryService inboundQueryService, PutawayService putawayService,
                                NewProductMaintenanceService newProductService,
                                ClaimService claimService,
                                ClaimQueryService claimQueryService,
                                ReturnService returnService,
                                ReturnQueryService returnQueryService,
                                InboundSettingsService inboundSettingsService,
                                TransshipmentGuardService transshipmentGuardService, WmsActorResolver actorResolver) {
        this.arrivalScanService = arrivalScanService;
        this.inboundService = inboundService;
        this.inboundQueryService = inboundQueryService;
        this.putawayService = putawayService;
        this.newProductService = newProductService;
        this.claimService = claimService;
        this.claimQueryService = claimQueryService;
        this.returnService = returnService;
        this.returnQueryService = returnQueryService;
        this.inboundSettingsService = inboundSettingsService;
        this.transshipmentGuardService = transshipmentGuardService;
        this.actorResolver = actorResolver;
    }

    // ---------------------------------------------------------- 入库单列表（契约 WMS v1.0.2 新增）

    /** 按仓列出入库单（可按状态筛选）：WMS 入库作业台列表页数据源，联调轮补齐。 */
    @GetMapping("/inbound-orders")
    public ApiResponse<List<InboundOrder>> listInboundOrders(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @RequestParam Long warehouseId,
                                                               @RequestParam(required = false) InboundOrder.Status status) {
        return ApiResponse.ok(inboundQueryService.listForWarehouse(tenantId, warehouseId, status));
    }

    /**
     * 入库单行级详情（契约 WMS v1.0.4 新增）：单头 + 明细行（预报/实收/已上架）+ 差异/补收记录行。
     * 数据范围与列表同口径（仓库维度）：warehouseId 必填，单据不属该仓按 404 处理。
     */
    @GetMapping("/inbound-orders/{id}")
    public ApiResponse<InboundQueryService.InboundOrderDetail> getInboundOrder(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestParam Long warehouseId) {
        return ApiResponse.ok(inboundQueryService.getDetailForWarehouse(tenantId, warehouseId, id));
    }

    // ---------------------------------------------------------- 到仓扫描 / 收货

    @PostMapping("/arrival-scans")
    public ApiResponse<ArrivalScanService.ScanResult> scan(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                           @RequestHeader(value = "Authorization", required = false) String authorization,
                                                           @RequestParam Long warehouseId,
                                                           @RequestParam @NotBlank(message = "条码不能为空") String barcode) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(arrivalScanService.scan(tenantId, warehouseId, barcode, operator));
    }

    public record ReceiveLineRequest(@NotNull(message = "入库单行不能为空") Long lineId, int qty) {
    }

    public record ReceiveRequest(@NotNull(message = "入库单不能为空") Long orderId, @Valid List<ReceiveLineRequest> lines,
                                 boolean confirmOverReceipt) {
    }

    @PostMapping("/inbound-orders/receive")
    public ApiResponse<InboundOrder> receive(@RequestHeader("X-Tenant-Id") Long tenantId,
                                             @RequestHeader(value = "Authorization", required = false) String authorization,
                                             @Valid @RequestBody ReceiveRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        InboundService.ReceiveCommand cmd = new InboundService.ReceiveCommand(req.orderId(),
                req.lines() == null ? List.of() : req.lines().stream()
                        .map(l -> new InboundService.ReceiveLine(l.lineId(), l.qty())).toList(),
                req.confirmOverReceipt());
        return ApiResponse.ok(inboundService.receive(tenantId, cmd, operator));
    }

    public record ReceiveBoxRequest(@NotNull(message = "入库单不能为空") Long orderId, @NotBlank(message = "箱唛号不能为空") String boxMarkNo, @NotNull(message = "产品不能为空") Long productId,
                                    int qty, boolean confirmOverReceipt, String boxBarcode, boolean asBox) {
    }

    @PostMapping("/inbound-orders/receive-box")
    public ApiResponse<InboundBox> receiveBox(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestHeader(value = "Authorization", required = false) String authorization,
                                              @Valid @RequestBody ReceiveBoxRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inboundService.receiveBox(tenantId, req.orderId(), req.boxMarkNo(), req.productId(),
                req.qty(), req.confirmOverReceipt(),
                req.boxBarcode() == null ? req.boxMarkNo() : req.boxBarcode(), req.asBox(), operator));
    }

    @PostMapping("/inbound-orders/{id}/finish-receiving")
    public ApiResponse<InboundOrder> finishReceiving(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestHeader(value = "Authorization", required = false) String authorization,
                                                     @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inboundService.finishReceiving(tenantId, id, operator));
    }

    @PostMapping("/inbound-orders/{orderId}/topup")
    public ApiResponse<PutawayOrder> receiveTopup(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable Long orderId, @RequestParam Long lineId,
                                                  @RequestParam int qty) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inboundService.receiveTopup(tenantId, orderId, lineId, qty, operator));
    }

    // ---------------------------------------------------------- 上架

    @GetMapping("/inbound-orders/{id}/putaway-orders")
    public ApiResponse<List<PutawayOrder>> putawayOrders(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @PathVariable Long id) {
        return ApiResponse.ok(putawayService.listPutawayOrders(tenantId, id));
    }

    /**
     * 按仓上架单列表（契约 WMS v1.0.28 新增，frontend/README §107 登记销项）：
     * 经入库单定界当前仓库（此前前端由入库单逐单派生），status 可选筛选，
     * 行带 inboundDocNo/customerId 回填，id 降序。
     */
    @GetMapping("/putaway-orders")
    public ApiResponse<List<PutawayService.PutawayOrderListView>> putawayOrdersByWarehouse(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) PutawayOrder.Status status) {
        return ApiResponse.ok(putawayService.listByWarehouse(tenantId, warehouseId, status));
    }

    @GetMapping("/putaway-orders/{id}/lines")
    public ApiResponse<List<PutawayLine>> putawayLines(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @PathVariable Long id) {
        return ApiResponse.ok(putawayService.listLines(tenantId, id));
    }

    public record CompletePutawayLineRequest(@NotNull(message = "上架单行不能为空") Long lineId, @NotNull(message = "库位不能为空") Long locationId, int qty) {
    }

    @PostMapping("/putaway-orders/{id}/complete-line")
    public ApiResponse<PutawayOrder> completePutawayLine(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @RequestHeader(value = "Authorization", required = false) String authorization,
                                                         @PathVariable Long id,
                                                         @Valid @RequestBody CompletePutawayLineRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(putawayService.completeLine(tenantId, id, req.lineId(), req.locationId(), req.qty(),
                operator));
    }

    // ---------------------------------------------------------- 新品维护

    @GetMapping("/new-products/pending")
    public ApiResponse<List<Product>> pendingNewProducts(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @RequestParam Long warehouseId) {
        return ApiResponse.ok(newProductService.listPendingQueue(tenantId, warehouseId));
    }

    public record MaintainProductRequest(@NotNull(message = "长度不能为空") BigDecimal lengthCm, @NotNull(message = "宽度不能为空") BigDecimal widthCm,
                                         @NotNull(message = "高度不能为空") BigDecimal heightCm, @NotNull(message = "重量不能为空") BigDecimal weightKg) {
    }

    @PostMapping("/new-products/{productId}/maintain")
    public ApiResponse<Product> maintainProduct(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @PathVariable Long productId,
                                                @Valid @RequestBody MaintainProductRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(newProductService.maintain(tenantId, productId, req.lengthCm(), req.widthCm(),
                req.heightCm(), req.weightKg(), operator));
    }

    // ---------------------------------------------------------- 认领

    public record CreateClaimRequest(@NotNull(message = "仓库不能为空") Long warehouseId, @NotBlank(message = "跟踪号不能为空") String trackingNo,
                                     ClaimOrder.OperationType operationType, Long customerId,
                                     Long stagingLocationId, String remark, List<String> imageUrls,
                                     LocalDate expiryDate) {
    }

    /**
     * 认领单列表（契约 WMS v1.0.28 新增，frontend/README §107 登记销项）：
     * 本仓定界（warehouseId 必填），status/keyword 可选筛选，分页口径同
     * OMP 认领读面（page 0 起、size 1~200、非法 400 明示），id 降序。
     */
    @GetMapping("/claims")
    public ApiResponse<ClaimQueryService.ClaimOrderPage> listClaims(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) ClaimOrder.Status status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(claimQueryService.pageForTenant(
                tenantId, status, null, warehouseId, keyword, page, size));
    }

    @PostMapping("/claims")
    public ApiResponse<ClaimOrder> createClaim(@RequestHeader("X-Tenant-Id") Long tenantId,
                                               @RequestHeader(value = "Authorization", required = false) String authorization,
                                               @Valid @RequestBody CreateClaimRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        ClaimService.CreateClaimCommand cmd = new ClaimService.CreateClaimCommand(
                req.warehouseId(), req.trackingNo(), req.operationType(), req.customerId(),
                req.stagingLocationId(), req.remark(), req.imageUrls(), req.expiryDate());
        return ApiResponse.ok(claimService.createClaim(tenantId, cmd, operator));
    }

    @GetMapping("/claims/{id}")
    public ApiResponse<ClaimOrder> getClaim(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(claimService.get(tenantId, id));
    }

    @PostMapping("/claims/{id}/convert-to-return")
    public ApiResponse<ReturnOrder> convertToReturn(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @RequestHeader(value = "Authorization", required = false) String authorization,
                                                    @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(claimService.convertToReturnOrder(tenantId, id, operator));
    }

    @PostMapping("/claims/{id}/convert-to-fba-inbound")
    public ApiResponse<InboundOrder> convertToFbaInbound(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @RequestHeader(value = "Authorization", required = false) String authorization,
                                                         @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(claimService.convertToFbaInbound(tenantId, id, operator));
    }

    // ---------------------------------------------------------- 退件作业

    /** 深挖三十四轮：WMS 退件列表（仓库维度分页，作业台三页签数据源）。 */
    @GetMapping("/return-orders")
    public ApiResponse<ReturnQueryService.ReturnOrderPage> listReturnOrders(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) ReturnOrder.Status status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(returnQueryService.pageForWarehouse(
                tenantId, warehouseId, status, keyword, page, size));
    }

    /** 深挖三十四轮：WMS 退件详情（单头 + 明细行）。 */
    @GetMapping("/return-orders/{id}")
    public ApiResponse<ReturnQueryService.ReturnOrderDetail> getReturnOrder(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(returnQueryService.detailForTenant(tenantId, id));
    }

    @PostMapping("/return-orders/{id}/register-arrival")
    public ApiResponse<ReturnOrder> registerArrival(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @RequestHeader(value = "Authorization", required = false) String authorization,
                                                    @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.registerArrival(tenantId, id, operator));
    }

    public record CountRequest(@NotNull(message = "退货单行不能为空") Long lineId, int goodQty, int defectiveQty) {
    }

    @PostMapping("/return-orders/{id}/count")
    public ApiResponse<ReturnOrder> count(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                          @Valid @RequestBody CountRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.count(tenantId, id, req.lineId(), req.goodQty(), req.defectiveQty(),
                operator));
    }

    @PostMapping("/return-orders/{id}/close-counting")
    public ApiResponse<ReturnOrder> closeCounting(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable Long id,
                                                  @RequestParam(defaultValue = "false") boolean confirm) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.closeCounting(tenantId, id, confirm, operator));
    }

    public record ProcessPartRequest(@NotNull(message = "退货单行不能为空") Long lineId, @NotNull(message = "库位不能为空") Long locationId) {
    }

    @PostMapping("/return-orders/{id}/process-good")
    public ApiResponse<ReturnOrder> processGood(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                                @Valid @RequestBody ProcessPartRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.processGoodPart(tenantId, id, req.lineId(), req.locationId(),
                operator));
    }

    /** 退件逐行可选库位（深挖三十五轮）：part=GOOD（默认）/DEFECTIVE，只下发本仓启用非虚拟匹配库区库位。 */
    @GetMapping("/return-orders/{id}/lines/{lineId}/location-candidates")
    public ApiResponse<ReturnService.LineLocationCandidates> returnLineLocationCandidates(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @PathVariable Long lineId,
            @org.springframework.web.bind.annotation.RequestParam(required = false) String part) {
        return ApiResponse.ok(returnService.locationCandidates(tenantId, id, lineId, part));
    }

    public record ProcessGoodLinesRequest(
            @jakarta.validation.constraints.NotEmpty(message = "逐行选位清单不能为空")
            java.util.List<ReturnService.GoodLineSelection> lines) {
    }

    /** 正品逐行选位批量上架（深挖三十五轮）：整批原子预检，任一行不合格整批拒绝。 */
    @PostMapping("/return-orders/{id}/process-good-lines")
    public ApiResponse<ReturnOrder> processGoodLines(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                                     @Valid @RequestBody ProcessGoodLinesRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.processGoodLines(tenantId, id, req.lines(), operator));
    }

    public record ProcessDefectiveLinesRequest(
            @jakarta.validation.constraints.NotEmpty(message = "逐行处置清单不能为空")
            java.util.List<ReturnService.DefectiveLineSelection> lines) {
    }

    /** 次品逐行批量处置（深挖三十六轮）：整批原子预检，任一行不合格整批拒绝。 */
    @PostMapping("/return-orders/{id}/process-defective-lines")
    public ApiResponse<ReturnOrder> processDefectiveLines(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                                          @Valid @RequestBody ProcessDefectiveLinesRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.processDefectiveLines(tenantId, id, req.lines(), operator));
    }

    public record ProcessDefectiveRequest(@NotNull(message = "退货单行不能为空") Long lineId,
                                          @NotBlank(message = "处置状态编码不能为空") String dispositionCode,
                                          Long locationId,
                                          String destination) {
    }

    @PostMapping("/return-orders/{id}/process-defective")
    public ApiResponse<ReturnOrder> processDefective(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestHeader(value = "Authorization", required = false) String authorization,
                                                     @PathVariable Long id,
                                                     @Valid @RequestBody ProcessDefectiveRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.processDefectivePart(tenantId, id, req.lineId(), req.dispositionCode(),
                req.locationId(), req.destination(), operator));
    }

    public record RequestDestructionRequest(@NotNull(message = "退货单行不能为空") Long lineId, @NotNull(message = "库位不能为空") Long locationId, boolean confirmed) {
    }

    @PostMapping("/return-orders/{id}/request-destruction")
    public ApiResponse<com.fleexspace.inbound.domain.DestructionAudit> requestDestruction(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
            @Valid @RequestBody RequestDestructionRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.requestDestruction(tenantId, id, req.lineId(), req.locationId(),
                req.confirmed(), operator));
    }

    @PostMapping("/destruction-audits/{auditId}/approve")
    public ApiResponse<com.fleexspace.inbound.domain.DestructionAudit> approveDestruction(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long auditId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.approveDestruction(tenantId, auditId, operator));
    }

    @PostMapping("/destruction-audits/{auditId}/reject")
    public ApiResponse<com.fleexspace.inbound.domain.DestructionAudit> rejectDestruction(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long auditId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(returnService.rejectDestruction(tenantId, auditId, operator));
    }

    // ---------------------------------------------------------- 入库设置（仓库级，契约 WMS v1.0.10 新增）

    /** 仓库入库设置视图：当前只含超收开关；无设置行时默认关（领星 WMS 设置默认口径）。 */
    public record InboundSettingsView(Long warehouseId, boolean allowOverReceipt) {
    }

    @GetMapping("/inbound-settings")
    public ApiResponse<InboundSettingsView> inboundSettings(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                             @RequestParam Long warehouseId) {
        return ApiResponse.ok(new InboundSettingsView(warehouseId,
                inboundSettingsService.isOverReceiptAllowed(tenantId, warehouseId)));
    }

    public record SetOverReceiptRequest(@NotNull(message = "仓库不能为空") Long warehouseId, boolean allowOverReceipt) {
    }

    /** 超收开关设置（TC-WP04-002 开启腿）：开启后收货超收仍须收货员二次确认（服务层双闸口径不变）。 */
    @PostMapping("/inbound-settings/over-receipt")
    public ApiResponse<InboundWarehouseSettings> setOverReceipt(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                @Valid @RequestBody SetOverReceiptRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inboundSettingsService.setAllowOverReceipt(tenantId, req.warehouseId(),
                req.allowOverReceipt(), operator));
    }

    // ---------------------------------------------------------- 转运选箱引导（契约 WMS v1.0.10 新增）

    /**
     * 按箱出库选箱引导（TC-WP04-017 引导腿）：有箱库存给箱框（BOX_FRAME + boxInventoryIds）、
     * 无箱库存但有散件给散件引导（LOOSE_PRODUCT_GUIDANCE + productLocationIds）、两者皆无 NONE。
     */
    @GetMapping("/transshipment/box-frame")
    public ApiResponse<TransshipmentGuardService.BoxFrameSelection> boxFrame(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestParam Long customerId,
            @RequestParam Long warehouseId, @RequestParam Long productId) {
        return ApiResponse.ok(transshipmentGuardService.selectBoxFrame(tenantId, customerId, warehouseId, productId));
    }
}
