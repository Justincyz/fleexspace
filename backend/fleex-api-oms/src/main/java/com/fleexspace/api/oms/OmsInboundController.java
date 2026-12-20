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
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * OMS：入库预报（WP-04 服务层，WP-10 契约轮次落 REST）。
 * 客户建预报单/提交/取消；差异与补收队列对客户可见（少收必有落点，批次 A 修正口径）；
 * 认领单列表供客户认领无主件。
 * 客户维度读面（列表/详情/差异确认，契约 v1.0.14）：范围由账号归属客户决定，
 * 不接受自报 customerId 扩权（与 OMS 出库列表同口径）。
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

    public record LineRequest(@NotNull(message = "产品不能为空") Long productId, int forecastQty) {
    }

    public record CreateInboundRequest(@NotNull(message = "客户不能为空") Long customerId, @NotNull(message = "仓库不能为空") Long warehouseId,
                                       InboundOrder.ArrivalType arrivalType, String trackingNo,
                                       Long stagingLocationId, @Valid List<LineRequest> lines,
                                       InboundOrder.LoadingType loadingType,
                                       java.time.LocalDate expectedArrivalDate) {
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
                req.loadingType(), req.expectedArrivalDate());
        return ApiResponse.ok(inboundService.createOrder(tenantId, cmd, account));
    }

    /**
     * 入库单列表（客户维度，契约 v1.0.14 新增）：账号定归属客户，客户只能见自己的单；
     * status / warehouseId / keyword（单号或跟踪号）/ 创建时间窗筛选 + 服务端分页。
     */
    @GetMapping
    public ApiResponse<InboundQueryService.InboundOrderPage> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                  @RequestParam String account,
                                                                  @RequestParam(required = false) InboundOrder.Status status,
                                                                  @RequestParam(required = false) Long warehouseId,
                                                                  @RequestParam(required = false) String keyword,
                                                                  @RequestParam(required = false)
                                                                  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                                                  Instant createdFrom,
                                                                  @RequestParam(required = false)
                                                                  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                                                                  Instant createdTo,
                                                                  @RequestParam(defaultValue = "0") int page,
                                                                  @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(queryService.pageForCustomer(tenantId, account, status, warehouseId,
                keyword, createdFrom, createdTo, page, size));
    }

    /**
     * 入库单行级详情（客户维度，契约 v1.0.14 新增）：单头 + 行三量（预报/实收/已上架）
     * + 箱明细 + 差异行；他客户单据按不存在处理（404）。
     */
    @GetMapping("/{id}")
    public ApiResponse<InboundQueryService.InboundOrderCustomerDetail> detail(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestParam String account) {
        return ApiResponse.ok(queryService.getDetailForCustomer(tenantId, account, id));
    }

    @PostMapping("/{id}/submit")
    public ApiResponse<InboundOrder> submit(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                            @RequestParam String account) {
        return ApiResponse.ok(inboundService.submitForCustomer(tenantId, account, id));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<InboundOrder> cancel(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                            @RequestParam String account) {
        return ApiResponse.ok(inboundService.cancelForCustomer(tenantId, account, id));
    }

    @GetMapping("/{id}/status")
    public ApiResponse<InboundOrder.Status> statusOf(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @PathVariable Long id,
                                                     @RequestParam String account) {
        return ApiResponse.ok(queryService.statusOfForCustomer(tenantId, account, id));
    }

    @GetMapping("/discrepancies")
    public ApiResponse<List<InboundDiscrepancy>> customerDiscrepancies(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                       @RequestParam Long customerId) {
        return ApiResponse.ok(inboundService.listCustomerDiscrepancies(tenantId, customerId));
    }

    /**
     * 差异客户确认（契约 v1.0.14 新增）：服务层 confirmDiscrepancy 接出 REST 面；
     * 账号定归属客户，他客户差异按不存在处理（404），重复确认回 409 原文。
     */
    @PostMapping("/discrepancies/{id}/confirm")
    public ApiResponse<InboundDiscrepancy> confirmDiscrepancy(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                              @PathVariable Long id,
                                                              @RequestParam String account) {
        return ApiResponse.ok(inboundService.confirmDiscrepancyForCustomer(tenantId, account, id, account));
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
