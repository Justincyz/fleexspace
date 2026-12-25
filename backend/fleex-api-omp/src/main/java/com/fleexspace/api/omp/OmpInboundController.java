package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.service.InboundQueryService;
import com.fleexspace.inbound.service.InboundService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMP：入库监管面（WP-04 服务层，WP-10 契约轮次落 REST）——入库单审核/驳回/取消、
 * 差异与补收队列监管。收货/上架作业在 WMS 端，预报创建在 OMS 端。
 * 少收落点口径（批次 A 修正）：差异必有记录 + 补收队列，OMP 在此可见可查。
 * WP-04 缺口补齐（契约 OMP v1.0.7）：取消二段式终态 complete-cancel（InboundService.completeCancel
 * 此前无 REST 端点，取消止于 CANCELLING）；认领到期手动触发在 OmpOpsController（运维面）。
 * 目录/列表补齐（契约 OMP v1.0.9）：入库单列表（租户维度，status/客户/仓库筛选 + 分页）——
 * 运维处置页拉 CANCELLING 清单做行级完成取消此前无列表可拉，只能按 ID 直达。
 */
@RestController
@RequestMapping("/api/omp/inbound-orders")
public class OmpInboundController {

    private final InboundService inboundService;
    private final InboundQueryService queryService;
    private final OmpActorResolver actorResolver;

    public OmpInboundController(InboundService inboundService, InboundQueryService queryService, OmpActorResolver actorResolver) {
        this.inboundService = inboundService;
        this.queryService = queryService;
        this.actorResolver = actorResolver;
    }

    /**
     * 入库单列表（租户维度监管）：status / customerId / warehouseId 可选筛选，
     * page 0 起、size 1~200 服务端分页（非法回 400 明示）；只回单头。
     */
    @GetMapping
    public ApiResponse<InboundQueryService.InboundOrderPage> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) InboundOrder.Status status,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(queryService.pageForTenant(tenantId, status, customerId, warehouseId, page, size));
    }

    @GetMapping("/{id}/status")
    public ApiResponse<InboundOrder.Status> statusOf(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @PathVariable Long id) {
        return ApiResponse.ok(queryService.statusOf(tenantId, id));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<InboundOrder> approve(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inboundService.approve(tenantId, id, operator));
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<InboundOrder> reject(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inboundService.reject(tenantId, id, operator));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<InboundOrder> cancel(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inboundService.cancel(tenantId, id, operator));
    }

    /** 完成取消（TC-WP04-004 终态腿）：仅 CANCELLING 可完成，落终态 CANCELLED；非 CANCELLING 回 409。 */
    @PostMapping("/{id}/complete-cancel")
    public ApiResponse<InboundOrder> completeCancel(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @RequestHeader(value = "Authorization", required = false) String authorization,
                                                    @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inboundService.completeCancel(tenantId, id, operator));
    }

    @GetMapping("/{id}/discrepancies")
    public ApiResponse<List<InboundDiscrepancy>> discrepancies(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @PathVariable Long id) {
        return ApiResponse.ok(inboundService.listDiscrepancies(tenantId, id));
    }

    @GetMapping("/topup-queue")
    public ApiResponse<List<InboundDiscrepancy>> topupQueue(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                            @RequestParam Long customerId) {
        return ApiResponse.ok(inboundService.listTopupQueue(tenantId, customerId));
    }
}
