package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.GlobalOrderQueryService;
import com.fleexspace.common.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * OMP：全局订单非认领监管读面（深挖三十五轮）——到货通知/一件代发出库/
 * 备货中转/退件四页签统一列表+详情（认领页签专面见 OmpClaimController）。
 * 只读监管，作业动作在 WMS/OMS 各单据面。
 */
@RestController
@RequestMapping("/api/omp/global-orders")
public class OmpGlobalOrderController {

    private final GlobalOrderQueryService queryService;

    public OmpGlobalOrderController(GlobalOrderQueryService queryService) {
        this.queryService = queryService;
    }

    /**
     * 全局订单列表（租户维度）：kind 必填；status 按该类状态枚举（出库为
     * OMS 状态）/ customerId / warehouseId / keyword（单号，到货与退件含
     * 跟踪号）可选筛选；page 0 起、size 1~200 服务端分页。
     */
    @GetMapping
    public ApiResponse<GlobalOrderQueryService.GlobalOrderPage> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam GlobalOrderQueryService.Kind kind,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(queryService.page(
                tenantId, kind, status, customerId, warehouseId, keyword, page, size));
    }

    @GetMapping("/{kind}/{id}")
    public ApiResponse<GlobalOrderQueryService.GlobalOrderRow> detail(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @PathVariable GlobalOrderQueryService.Kind kind,
            @PathVariable Long id) {
        return ApiResponse.ok(queryService.detail(tenantId, kind, id));
    }
}
