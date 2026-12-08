package com.fleexspace.api.wms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.domain.ExceptionParcelAction;
import com.fleexspace.inbound.service.ExceptionParcelService;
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
 * WMS：异常件处理（契约 WMS v1.0.7 新增，规格 §10.1 + §3.3 出库组「异常件处理」页）。
 * 队列端点汇集三类包裹级现场异常（现场登记异常件 / 待认领与到期认领单 / 待确认收货差异），
 * 每件带落点库位、关联单据、登记时间与责任队列；处理动作只作用于现场登记异常件
 * （认领单与差异各有既有处置流程，队列里只读汇集）。关闭必须有去向，销毁走二次确认 + 审批。
 */
@RestController
@RequestMapping("/api/wms")
public class WmsExceptionParcelController {

    private final ExceptionParcelService exceptionParcelService;

    public WmsExceptionParcelController(ExceptionParcelService exceptionParcelService) {
        this.exceptionParcelService = exceptionParcelService;
    }

    // ---------------------------------------------------------- 队列与登记

    /** 异常件队列（仓库维度，type/status 可筛；status 缺省 OPEN = 未出清）。 */
    @GetMapping("/exception-parcels")
    public ApiResponse<List<ExceptionParcelService.QueueItem>> listQueue(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) ExceptionParcelService.QueueType type,
            @RequestParam(required = false) ExceptionParcelService.QueueStatus status) {
        return ApiResponse.ok(exceptionParcelService.listQueue(tenantId, warehouseId, type, status));
    }

    public record RegisterRequest(@NotNull Long warehouseId, @NotNull ExceptionParcel.Type type,
                                  String trackingNo, Long customerId, Long productId, int qty,
                                  @NotNull Long locationId, String sourceDocNo, String remark) {
    }

    /** 登记现场异常件（破损/缺货）：落点库位必填，登记即入异常件队列并留痕。 */
    @PostMapping("/exception-parcels")
    public ApiResponse<ExceptionParcel> register(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @Valid @RequestBody RegisterRequest req) {
        return ApiResponse.ok(exceptionParcelService.register(tenantId,
                new ExceptionParcelService.RegisterCommand(req.warehouseId(), req.type(), req.trackingNo(),
                        req.customerId(), req.productId(), req.qty(), req.locationId(),
                        req.sourceDocNo(), req.remark()),
                "wms-operator"));
    }

    /** 异常件详情：登记单 + 全部处理留痕。 */
    @GetMapping("/exception-parcels/{id}")
    public ApiResponse<ExceptionParcelService.ParcelDetail> getDetail(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(exceptionParcelService.getDetail(tenantId, id));
    }

    @GetMapping("/exception-parcels/{id}/actions")
    public ApiResponse<List<ExceptionParcelAction>> listActions(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(exceptionParcelService.listActions(tenantId, id));
    }

    // ---------------------------------------------------------- 处理动作

    public record RemarkRequest(String remark) {
    }

    /** 移入异常区：落点转本仓系统虚拟库位（异常区），状态仍为待处理。 */
    @PostMapping("/exception-parcels/{id}/move-to-abnormal-zone")
    public ApiResponse<ExceptionParcel> moveToAbnormalZone(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                           @PathVariable Long id,
                                                           @Valid @RequestBody(required = false) RemarkRequest req) {
        return ApiResponse.ok(exceptionParcelService.moveToAbnormalZone(tenantId, id,
                req == null ? null : req.remark(), "wms-operator"));
    }

    /** 转认领：生成入库认领单承接，异常件以认领单号为去向关闭。 */
    @PostMapping("/exception-parcels/{id}/convert-to-claim")
    public ApiResponse<ExceptionParcel> convertToClaim(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @PathVariable Long id,
                                                       @Valid @RequestBody(required = false) RemarkRequest req) {
        return ApiResponse.ok(exceptionParcelService.convertToClaim(tenantId, id,
                req == null ? null : req.remark(), "wms-operator"));
    }

    public record ConfirmDispositionRequest(@NotNull ExceptionParcel.Disposition disposition,
                                              Long defectiveLocationId, String remark) {
    }

    /** 确认异常处置并关闭：转次品（次品入账）/ 退回 / 移除异常恢复；销毁不在此入口。 */
    @PostMapping("/exception-parcels/{id}/confirm-disposition")
    public ApiResponse<ExceptionParcel> confirmDisposition(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                           @PathVariable Long id,
                                                           @Valid @RequestBody ConfirmDispositionRequest req) {
        return ApiResponse.ok(exceptionParcelService.confirmDisposition(tenantId, id, req.disposition(),
                req.defectiveLocationId(), req.remark(), "wms-operator"));
    }

    public record RequestDestructionRequest(boolean confirmed, String remark) {
    }

    /** 销毁申请：须二次确认（confirmed=true），提交后进入待审批。 */
    @PostMapping("/exception-parcels/{id}/request-destruction")
    public ApiResponse<ExceptionParcel> requestDestruction(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                           @PathVariable Long id,
                                                           @Valid @RequestBody RequestDestructionRequest req) {
        return ApiResponse.ok(exceptionParcelService.requestDestruction(tenantId, id, req.confirmed(),
                req.remark(), "wms-operator"));
    }

    @PostMapping("/exception-parcels/{id}/approve-destruction")
    public ApiResponse<ExceptionParcel> approveDestruction(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                           @PathVariable Long id,
                                                           @Valid @RequestBody(required = false) RemarkRequest req) {
        return ApiResponse.ok(exceptionParcelService.approveDestruction(tenantId, id,
                req == null ? null : req.remark(), "wms-operator"));
    }

    @PostMapping("/exception-parcels/{id}/reject-destruction")
    public ApiResponse<ExceptionParcel> rejectDestruction(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                          @PathVariable Long id,
                                                          @Valid @RequestBody(required = false) RemarkRequest req) {
        return ApiResponse.ok(exceptionParcelService.rejectDestruction(tenantId, id,
                req == null ? null : req.remark(), "wms-operator"));
    }
}
