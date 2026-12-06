package com.fleexspace.api.omp;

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
 */
@RestController
@RequestMapping("/api/omp/inbound-orders")
public class OmpInboundController {

    private final InboundService inboundService;
    private final InboundQueryService queryService;

    public OmpInboundController(InboundService inboundService, InboundQueryService queryService) {
        this.inboundService = inboundService;
        this.queryService = queryService;
    }

    @GetMapping("/{id}/status")
    public ApiResponse<InboundOrder.Status> statusOf(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @PathVariable Long id) {
        return ApiResponse.ok(queryService.statusOf(tenantId, id));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<InboundOrder> approve(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(inboundService.approve(tenantId, id, "omp-admin"));
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<InboundOrder> reject(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(inboundService.reject(tenantId, id, "omp-admin"));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<InboundOrder> cancel(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(inboundService.cancel(tenantId, id, "omp-admin"));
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
