package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.service.ClaimQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * OMP：认领单监管读面（盘点 A25，QA 第 65 轮未覆盖登记）——认领单列表/详情。
 * 建单与转单作业在 WMS 端、客户认领在 OMS 端；OMP 在此监管待认领积压、
 * 指定客户与到期单（失效日期三端同源，规格 §5.6）。
 */
@RestController
@RequestMapping("/api/omp/claims")
public class OmpClaimController {

    private final ClaimQueryService queryService;

    public OmpClaimController(ClaimQueryService queryService) {
        this.queryService = queryService;
    }

    /**
     * 认领单列表（租户维度监管）：status / customerId / warehouseId / keyword
     * （单号或跟踪号）可选筛选，page 0 起、size 1~200 服务端分页（非法回 400
     * 明示）；只回单头。
     */
    @GetMapping
    public ApiResponse<ClaimQueryService.ClaimOrderPage> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) ClaimOrder.Status status,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(queryService.pageForTenant(
                tenantId, status, customerId, warehouseId, keyword, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<ClaimOrder> detail(@RequestHeader("X-Tenant-Id") Long tenantId,
                                          @PathVariable Long id) {
        return ApiResponse.ok(queryService.getForTenant(tenantId, id));
    }
}
