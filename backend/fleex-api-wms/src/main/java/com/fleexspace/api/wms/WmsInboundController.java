package com.fleexspace.api.wms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.InboundBox;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayLine;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.service.ArrivalScanService;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.inbound.service.InboundQueryService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.NewProductMaintenanceService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.masterdata.domain.Product;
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
import java.time.LocalDate;
import java.util.List;

/**
 * WMS：入库作业面（WP-04 服务层，WP-10 契约轮次落 REST）——到仓扫描、收货/逐箱收货/结束收货、
 * 上架、新品维护队列、认领建单与转单、退件清点与处理、销毁申请。
 * 销毁修正口径（批次 D）：申请→审批→留痕，禁止一键无痕销毁，审批动作在本控制器 approve/reject。
 */
@RestController
@RequestMapping("/api/wms")
public class WmsInboundController {

    private final ArrivalScanService arrivalScanService;
    private final InboundService inboundService;
    private final InboundQueryService inboundQueryService;
    private final PutawayService putawayService;
    private final NewProductMaintenanceService newProductService;
    private final ClaimService claimService;
    private final ReturnService returnService;

    public WmsInboundController(ArrivalScanService arrivalScanService, InboundService inboundService,
                                InboundQueryService inboundQueryService, PutawayService putawayService,
                                NewProductMaintenanceService newProductService,
                                ClaimService claimService, ReturnService returnService) {
        this.arrivalScanService = arrivalScanService;
        this.inboundService = inboundService;
        this.inboundQueryService = inboundQueryService;
        this.putawayService = putawayService;
        this.newProductService = newProductService;
        this.claimService = claimService;
        this.returnService = returnService;
    }

    // ---------------------------------------------------------- 入库单列表（契约 WMS v1.0.2 新增）

    /** 按仓列出入库单（可按状态筛选）：WMS 入库作业台列表页数据源，联调轮补齐。 */
    @GetMapping("/inbound-orders")
    public ApiResponse<List<InboundOrder>> listInboundOrders(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @RequestParam Long warehouseId,
                                                               @RequestParam(required = false) InboundOrder.Status status) {
        return ApiResponse.ok(inboundQueryService.listForWarehouse(tenantId, warehouseId, status));
    }

    // ---------------------------------------------------------- 到仓扫描 / 收货

    @PostMapping("/arrival-scans")
    public ApiResponse<ArrivalScanService.ScanResult> scan(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                           @RequestParam Long warehouseId,
                                                           @RequestParam @NotBlank String barcode) {
        return ApiResponse.ok(arrivalScanService.scan(tenantId, warehouseId, barcode, "wms-operator"));
    }

    public record ReceiveLineRequest(@NotNull Long lineId, int qty) {
    }

    public record ReceiveRequest(@NotNull Long orderId, List<ReceiveLineRequest> lines,
                                 boolean confirmOverReceipt) {
    }

    @PostMapping("/inbound-orders/receive")
    public ApiResponse<InboundOrder> receive(@RequestHeader("X-Tenant-Id") Long tenantId,
                                             @RequestBody ReceiveRequest req) {
        InboundService.ReceiveCommand cmd = new InboundService.ReceiveCommand(req.orderId(),
                req.lines() == null ? List.of() : req.lines().stream()
                        .map(l -> new InboundService.ReceiveLine(l.lineId(), l.qty())).toList(),
                req.confirmOverReceipt());
        return ApiResponse.ok(inboundService.receive(tenantId, cmd, "wms-operator"));
    }

    public record ReceiveBoxRequest(@NotNull Long orderId, @NotBlank String boxMarkNo, @NotNull Long productId,
                                    int qty, boolean confirmOverReceipt, String boxBarcode, boolean asBox) {
    }

    @PostMapping("/inbound-orders/receive-box")
    public ApiResponse<InboundBox> receiveBox(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestBody ReceiveBoxRequest req) {
        return ApiResponse.ok(inboundService.receiveBox(tenantId, req.orderId(), req.boxMarkNo(), req.productId(),
                req.qty(), req.confirmOverReceipt(),
                req.boxBarcode() == null ? req.boxMarkNo() : req.boxBarcode(), req.asBox(), "wms-operator"));
    }

    @PostMapping("/inbound-orders/{id}/finish-receiving")
    public ApiResponse<InboundOrder> finishReceiving(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @PathVariable Long id) {
        return ApiResponse.ok(inboundService.finishReceiving(tenantId, id, "wms-operator"));
    }

    @PostMapping("/inbound-orders/{orderId}/topup")
    public ApiResponse<PutawayOrder> receiveTopup(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @PathVariable Long orderId, @RequestParam Long lineId,
                                                  @RequestParam int qty) {
        return ApiResponse.ok(inboundService.receiveTopup(tenantId, orderId, lineId, qty, "wms-operator"));
    }

    // ---------------------------------------------------------- 上架

    @GetMapping("/inbound-orders/{id}/putaway-orders")
    public ApiResponse<List<PutawayOrder>> putawayOrders(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @PathVariable Long id) {
        return ApiResponse.ok(putawayService.listPutawayOrders(tenantId, id));
    }

    @GetMapping("/putaway-orders/{id}/lines")
    public ApiResponse<List<PutawayLine>> putawayLines(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @PathVariable Long id) {
        return ApiResponse.ok(putawayService.listLines(tenantId, id));
    }

    public record CompletePutawayLineRequest(@NotNull Long lineId, @NotNull Long locationId, int qty) {
    }

    @PostMapping("/putaway-orders/{id}/complete-line")
    public ApiResponse<PutawayOrder> completePutawayLine(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @PathVariable Long id,
                                                         @RequestBody CompletePutawayLineRequest req) {
        return ApiResponse.ok(putawayService.completeLine(tenantId, id, req.lineId(), req.locationId(), req.qty(),
                "wms-operator"));
    }

    // ---------------------------------------------------------- 新品维护

    @GetMapping("/new-products/pending")
    public ApiResponse<List<Product>> pendingNewProducts(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @RequestParam Long warehouseId) {
        return ApiResponse.ok(newProductService.listPendingQueue(tenantId, warehouseId));
    }

    public record MaintainProductRequest(@NotNull BigDecimal lengthCm, @NotNull BigDecimal widthCm,
                                         @NotNull BigDecimal heightCm, @NotNull BigDecimal weightKg) {
    }

    @PostMapping("/new-products/{productId}/maintain")
    public ApiResponse<Product> maintainProduct(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @PathVariable Long productId,
                                                @RequestBody MaintainProductRequest req) {
        return ApiResponse.ok(newProductService.maintain(tenantId, productId, req.lengthCm(), req.widthCm(),
                req.heightCm(), req.weightKg(), "wms-operator"));
    }

    // ---------------------------------------------------------- 认领

    public record CreateClaimRequest(@NotNull Long warehouseId, @NotBlank String trackingNo,
                                     ClaimOrder.OperationType operationType, Long customerId,
                                     Long stagingLocationId, String remark, List<String> imageUrls,
                                     LocalDate expiryDate) {
    }

    @PostMapping("/claims")
    public ApiResponse<ClaimOrder> createClaim(@RequestHeader("X-Tenant-Id") Long tenantId,
                                               @RequestBody CreateClaimRequest req) {
        ClaimService.CreateClaimCommand cmd = new ClaimService.CreateClaimCommand(
                req.warehouseId(), req.trackingNo(), req.operationType(), req.customerId(),
                req.stagingLocationId(), req.remark(), req.imageUrls(), req.expiryDate());
        return ApiResponse.ok(claimService.createClaim(tenantId, cmd, "wms-operator"));
    }

    @GetMapping("/claims/{id}")
    public ApiResponse<ClaimOrder> getClaim(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(claimService.get(tenantId, id));
    }

    @PostMapping("/claims/{id}/convert-to-return")
    public ApiResponse<ReturnOrder> convertToReturn(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @PathVariable Long id) {
        return ApiResponse.ok(claimService.convertToReturnOrder(tenantId, id, "wms-operator"));
    }

    @PostMapping("/claims/{id}/convert-to-fba-inbound")
    public ApiResponse<InboundOrder> convertToFbaInbound(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @PathVariable Long id) {
        return ApiResponse.ok(claimService.convertToFbaInbound(tenantId, id, "wms-operator"));
    }

    // ---------------------------------------------------------- 退件作业

    @PostMapping("/return-orders/{id}/register-arrival")
    public ApiResponse<ReturnOrder> registerArrival(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @PathVariable Long id) {
        return ApiResponse.ok(returnService.registerArrival(tenantId, id, "wms-operator"));
    }

    public record CountRequest(@NotNull Long lineId, int goodQty, int defectiveQty) {
    }

    @PostMapping("/return-orders/{id}/count")
    public ApiResponse<ReturnOrder> count(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                          @RequestBody CountRequest req) {
        return ApiResponse.ok(returnService.count(tenantId, id, req.lineId(), req.goodQty(), req.defectiveQty(),
                "wms-operator"));
    }

    @PostMapping("/return-orders/{id}/close-counting")
    public ApiResponse<ReturnOrder> closeCounting(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @PathVariable Long id,
                                                  @RequestParam(defaultValue = "false") boolean confirm) {
        return ApiResponse.ok(returnService.closeCounting(tenantId, id, confirm, "wms-operator"));
    }

    public record ProcessPartRequest(@NotNull Long lineId, @NotNull Long locationId) {
    }

    @PostMapping("/return-orders/{id}/process-good")
    public ApiResponse<ReturnOrder> processGood(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                                @RequestBody ProcessPartRequest req) {
        return ApiResponse.ok(returnService.processGoodPart(tenantId, id, req.lineId(), req.locationId(),
                "wms-operator"));
    }

    public record ProcessDefectiveRequest(@NotNull Long lineId,
                                          @NotNull com.fleexspace.inbound.domain.ReturnLine.DefectiveDisposition disposition,
                                          @NotNull Long locationId) {
    }

    @PostMapping("/return-orders/{id}/process-defective")
    public ApiResponse<ReturnOrder> processDefective(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @PathVariable Long id,
                                                     @RequestBody ProcessDefectiveRequest req) {
        return ApiResponse.ok(returnService.processDefectivePart(tenantId, id, req.lineId(), req.disposition(),
                req.locationId(), "wms-operator"));
    }

    public record RequestDestructionRequest(@NotNull Long lineId, @NotNull Long locationId, boolean confirmed) {
    }

    @PostMapping("/return-orders/{id}/request-destruction")
    public ApiResponse<com.fleexspace.inbound.domain.DestructionAudit> requestDestruction(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestBody RequestDestructionRequest req) {
        return ApiResponse.ok(returnService.requestDestruction(tenantId, id, req.lineId(), req.locationId(),
                req.confirmed(), "wms-operator"));
    }

    @PostMapping("/destruction-audits/{auditId}/approve")
    public ApiResponse<com.fleexspace.inbound.domain.DestructionAudit> approveDestruction(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long auditId) {
        return ApiResponse.ok(returnService.approveDestruction(tenantId, auditId, "wms-operator"));
    }

    @PostMapping("/destruction-audits/{auditId}/reject")
    public ApiResponse<com.fleexspace.inbound.domain.DestructionAudit> rejectDestruction(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long auditId) {
        return ApiResponse.ok(returnService.rejectDestruction(tenantId, auditId, "wms-operator"));
    }
}
