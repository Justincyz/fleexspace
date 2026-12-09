package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.service.ReturnService;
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
 * OMS：退件单（WP-04 服务层，WP-10 契约轮次落 REST）。
 * 客户可建类型由服务层 omsCreatableTypes 给出；清点/处理在 WMS 端，销毁走审批（OMP/WMS）。
 */
@RestController
@RequestMapping("/api/oms/return-orders")
public class OmsReturnController {

    private final ReturnService returnService;

    public OmsReturnController(ReturnService returnService) {
        this.returnService = returnService;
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

    @GetMapping("/{id}")
    public ApiResponse<ReturnOrder> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(returnService.get(tenantId, id));
    }

    @GetMapping("/{id}/lines")
    public ApiResponse<List<ReturnLine>> lines(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(returnService.listLines(tenantId, id));
    }

    @PostMapping("/{id}/request-return-outbound")
    public ApiResponse<ReturnOrder> requestReturnOutbound(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                          @PathVariable Long id, @RequestParam String account) {
        return ApiResponse.ok(returnService.requestReturnOutbound(tenantId, id, account));
    }
}
