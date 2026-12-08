package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.inbound.service.InboundQueryService;
import com.fleexspace.inbound.service.InboundService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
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
 * OMS：入库预报（WP-04 服务层，WP-10 契约轮次落 REST）。
 * 客户建预报单/提交/取消；差异与补收队列对客户可见（少收必有落点，批次 A 修正口径）；
 * 认领单列表供客户认领无主件。
 */
@RestController
@RequestMapping("/api/oms/inbound-orders")
public class OmsInboundController {

    private final InboundService inboundService;
    private final InboundQueryService queryService;
    private final ClaimService claimService;

    public OmsInboundController(InboundService inboundService, InboundQueryService queryService,
                                ClaimService claimService) {
        this.inboundService = inboundService;
        this.queryService = queryService;
        this.claimService = claimService;
    }

    public record LineRequest(@NotNull Long productId, int forecastQty) {
    }

    public record CreateInboundRequest(@NotNull Long customerId, @NotNull Long warehouseId,
                                       InboundOrder.ArrivalType arrivalType, String trackingNo,
                                       Long stagingLocationId, @Valid List<LineRequest> lines,
                                       InboundOrder.LoadingType loadingType) {
    }

    @PostMapping
    public ApiResponse<InboundOrder> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                            @RequestParam String account,
                                            @Valid @RequestBody CreateInboundRequest req) {
        InboundService.CreateInboundCommand cmd = new InboundService.CreateInboundCommand(
                req.customerId(), req.warehouseId(), req.arrivalType(), req.trackingNo(),
                req.stagingLocationId(),
                req.lines() == null ? List.of() : req.lines().stream()
                        .map(l -> new InboundService.LineSpec(l.productId(), l.forecastQty())).toList(),
                req.loadingType());
        return ApiResponse.ok(inboundService.createOrder(tenantId, cmd, account));
    }

    @PostMapping("/{id}/submit")
    public ApiResponse<InboundOrder> submit(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                            @RequestParam String account) {
        return ApiResponse.ok(inboundService.submit(tenantId, id, account));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<InboundOrder> cancel(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                            @RequestParam String account) {
        return ApiResponse.ok(inboundService.cancel(tenantId, id, account));
    }

    @GetMapping("/{id}/status")
    public ApiResponse<InboundOrder.Status> statusOf(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @PathVariable Long id) {
        return ApiResponse.ok(queryService.statusOf(tenantId, id));
    }

    @GetMapping("/discrepancies")
    public ApiResponse<List<InboundDiscrepancy>> customerDiscrepancies(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                       @RequestParam Long customerId) {
        return ApiResponse.ok(inboundService.listCustomerDiscrepancies(tenantId, customerId));
    }

    @GetMapping("/claims")
    public ApiResponse<List<ClaimOrder>> claims(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestParam Long customerId) {
        return ApiResponse.ok(claimService.listForCustomer(tenantId, customerId));
    }

    @PostMapping("/claims/{claimId}/claim")
    public ApiResponse<ClaimOrder> claim(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long claimId,
                                         @RequestParam Long customerId, @RequestParam String account) {
        return ApiResponse.ok(claimService.claim(tenantId, claimId, customerId, account));
    }
}
