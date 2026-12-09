package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.service.TransshipmentGuardService;
import com.fleexspace.outbound.domain.TransshipmentOrder;
import com.fleexspace.outbound.service.TransshipmentService;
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

import java.math.BigDecimal;
import java.util.List;

/**
 * OMS：转运单（WP-05 服务层 TransshipmentService，转运单 REST 端点补齐包落 REST，契约 OMS v1.0.8）。
 * 范围守卫在服务层：客户范围由账号归属决定（与出库单同口径）——账号不存在 404 ACCOUNT_NOT_FOUND；
 * 建单客户与账号归属不一致 403 FORBIDDEN；详情属他人客户 403 FORBIDDEN。
 * 建单守卫：目的地为 FBA 时必须先有附件（attachmentCount ≥ 1），无附件 400（WP-04 守卫口径前移明示）。
 * 转运全程不生成费用单；计费基数留痕经详情下发（lines[].line.feeTraceNote + traces[]）。
 */
@RestController
@RequestMapping("/api/oms/transshipment-orders")
public class OmsTransshipmentController {

    private final TransshipmentService transshipmentService;

    public OmsTransshipmentController(TransshipmentService transshipmentService) {
        this.transshipmentService = transshipmentService;
    }

    public record LineRequest(@NotNull(message = "产品不能为空") Long productId, List<BigDecimal> boxWeightsKg) {
    }

    public record CreateTransshipmentRequest(@NotNull(message = "客户不能为空") Long customerId, @NotNull(message = "仓库不能为空") Long warehouseId,
                                             TransshipmentGuardService.DestinationType destinationType,
                                             int attachmentCount,
                                             @NotNull(message = "明细行不能为空") @Valid List<LineRequest> lines) {
    }

    @PostMapping
    public ApiResponse<TransshipmentOrder> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestParam String account,
                                                  @Valid @RequestBody CreateTransshipmentRequest req) {
        TransshipmentService.CreateTransshipmentCommand cmd = new TransshipmentService.CreateTransshipmentCommand(
                req.customerId(), req.warehouseId(), req.destinationType(), req.attachmentCount(),
                req.lines() == null ? null : req.lines().stream()
                        .map(l -> new TransshipmentService.LineSpec(l.productId(), l.boxWeightsKg())).toList());
        return ApiResponse.ok(transshipmentService.createOrderForAccount(tenantId, cmd, account));
    }

    /** 转运单列表（客户维度由账号归属定，可按转运单状态筛选）。 */
    @GetMapping
    public ApiResponse<List<TransshipmentOrder>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                      @RequestParam String account,
                                                      @RequestParam(required = false) TransshipmentOrder.Status status) {
        return ApiResponse.ok(transshipmentService.listForAccount(tenantId, account, status));
    }

    /** 转运单详情：单头 + 行（含逐箱明细与计费留痕 feeTraceNote）+ 全程留痕（含 SHIP_BLOCKED 拦截）。 */
    @GetMapping("/{id}")
    public ApiResponse<TransshipmentService.TransshipmentView> get(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                   @PathVariable Long id,
                                                                   @RequestParam String account) {
        return ApiResponse.ok(transshipmentService.getViewForAccount(tenantId, account, id));
    }
}
