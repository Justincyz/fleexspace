package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.service.ExceptionParcelQueryService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * OMS：异常件只读可见面（契约 OMS v1.0.16 新增，规格 §10.1「异常件（破损/缺货）」行
 * 「WMS 异常件队列 + OMS 可见」）。
 * 客户范围由账号归属决定（account 定客户，不接受自报 customerId 扩权，与 OMS 入库
 * 列表同口径）；行形状与 WMS 异常件队列行逐项对齐、物理落点（库位 id + 编码）恒
 * 呈现。本控制器只有 GET：处置确认/转认领/销毁审批等写动作仍走 WMS/OMP 既有链，
 * OMS 面无任何写端点（写方法请求回 405）。
 */
@RestController
@RequestMapping("/api/oms/exception-parcels")
public class OmsExceptionParcelController {

    private final ExceptionParcelQueryService queryService;

    public OmsExceptionParcelController(ExceptionParcelQueryService queryService) {
        this.queryService = queryService;
    }

    /**
     * 异常件列表（客户维度）：账号定归属客户，客户只能见自己的异常件；
     * status / type / warehouseId / 创建时间窗筛选 + 服务端分页，只回队列行。
     */
    @GetMapping
    public ApiResponse<ExceptionParcelQueryService.ExceptionParcelPage> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @RequestParam(required = false) ExceptionParcel.Status status,
            @RequestParam(required = false) ExceptionParcel.Type type,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            Instant createdFrom,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            Instant createdTo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(queryService.pageForCustomer(tenantId, account, status, type,
                warehouseId, createdFrom, createdTo, page, size));
    }

    /**
     * 异常件详情（客户维度）：单据本体 + 落点编码 + 全部处置留痕；
     * 他客户/无主件/不存在一律回 404，不泄露存在性。
     */
    @GetMapping("/{id}")
    public ApiResponse<ExceptionParcelQueryService.ExceptionParcelCustomerDetail> detail(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestParam String account) {
        return ApiResponse.ok(queryService.getDetailForCustomer(tenantId, account, id));
    }
}
