package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.service.ReturnQueryService;
import com.fleexspace.inbound.service.ReturnService;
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
 * OMS：退件单（WP-04 服务层，WP-10 契约轮次落 REST）。
 * 客户可建类型由服务层 omsCreatableTypes 给出；清点/处理在 WMS 端，销毁走审批（OMP/WMS）。
 * 客户维度读面与申请动作按账号归属定界（契约 OMS v1.0.19 收口，与入库列表面
 * §55 / 异常件面 §60 同口径）：不接受自报 customerId 扩权，他人单据一律 404。
 */
@RestController
@RequestMapping("/api/oms/return-orders")
public class OmsReturnController {

    private final ReturnService returnService;
    private final ReturnQueryService returnQueryService;

    public OmsReturnController(ReturnService returnService, ReturnQueryService returnQueryService) {
        this.returnService = returnService;
        this.returnQueryService = returnQueryService;
    }

    public record LineRequest(@NotNull(message = "产品不能为空") Long productId, int forecastQty) {
    }

    public record CreateReturnRequest(@NotNull(message = "退货类型不能为空") ReturnOrder.Type type, @NotNull(message = "客户不能为空") Long customerId,
                                      @NotNull(message = "仓库不能为空") Long warehouseId, String trackingNo, String removalOrderNo,
                                      boolean fba, @Valid List<LineRequest> lines) {
    }

    @GetMapping("/creatable-types")
    public ApiResponse<List<ReturnOrder.Type>> creatableTypes() {
        return ApiResponse.ok(returnService.omsCreatableTypes());
    }

    @PostMapping
    public ApiResponse<ReturnOrder> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestParam String account,
                                           @Valid @RequestBody CreateReturnRequest req) {
        ReturnService.CreateReturnCommand cmd = new ReturnService.CreateReturnCommand(
                req.type(), req.customerId(), req.warehouseId(), req.trackingNo(), req.removalOrderNo(),
                req.fba(),
                req.lines() == null ? List.of() : req.lines().stream()
                        .map(l -> new ReturnService.LineSpec(l.productId(), l.forecastQty())).toList());
        return ApiResponse.ok(returnService.createReturn(tenantId, cmd, account));
    }

    /**
     * 退件单列表（客户维度，契约 v1.0.19 新增）：账号定归属客户，客户只能见自己的
     * 退件单；status / requested（退货出库申请标记）/ warehouseId / keyword（单号
     * 或跟踪号）/ 创建时间窗筛选 + 服务端分页，只回单头（明细行走 lines 端点）。
     */
    @GetMapping
    public ApiResponse<ReturnQueryService.ReturnOrderPage> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                @RequestParam String account,
                                                                @RequestParam(required = false) ReturnOrder.Status status,
                                                                @RequestParam(required = false) Boolean requested,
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
        return ApiResponse.ok(returnQueryService.pageForCustomer(tenantId, account, status, requested,
                warehouseId, keyword, createdFrom, createdTo, page, size));
    }

    /**
     * 退件单详情（客户维度，契约 v1.0.19 定界收口）：账号定归属客户；他人单据
     * 按不存在处理（404）。此前为租户维度，本版起须下发 account。
     */
    @GetMapping("/{id}")
    public ApiResponse<ReturnOrder> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                        @RequestParam String account) {
        return ApiResponse.ok(returnQueryService.getForCustomer(tenantId, account, id));
    }

    /** 退件单明细行（客户维度，契约 v1.0.19 定界收口）：定界口径与详情一致。 */
    @GetMapping("/{id}/lines")
    public ApiResponse<List<ReturnLine>> lines(@RequestHeader("X-Tenant-Id") Long tenantId,
                                               @PathVariable Long id, @RequestParam String account) {
        return ApiResponse.ok(returnQueryService.listLinesForCustomer(tenantId, account, id));
    }

    /**
     * 申请退货出库（客户维度，契约 v1.0.19 定界收口）：定界先于 FBA 守卫——
     * 他人单据一律 404，本人非 FBA 单仍回 400 原文（守卫口径不变）。
     */
    @PostMapping("/{id}/request-return-outbound")
    public ApiResponse<ReturnOrder> requestReturnOutbound(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                          @PathVariable Long id, @RequestParam String account) {
        return ApiResponse.ok(returnService.requestReturnOutboundForCustomer(tenantId, account, id, account));
    }
}
