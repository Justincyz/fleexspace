package com.fleexspace.api.wms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.service.DispositionStateService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 核查处置状态配置端点（契约 WMS v1.0.15，D0010）：处置状态集数据化——列表（首访懒种子
 * 三内置态：BRAND_NEW 全新入库 / REPAIR_RETURN 返修商家 / DISPOSE 弃置）、新增自定义状态、
 * 修改可变字段（名称/计费动作/去向要求/排序/启停）。状态代码、落点动作、适用部分建后不可变。
 */
@RestController
@RequestMapping("/api/wms/disposition-states")
public class WmsDispositionStateController {

    private final DispositionStateService dispositionStateService;

    public WmsDispositionStateController(DispositionStateService dispositionStateService) {
        this.dispositionStateService = dispositionStateService;
    }

    @GetMapping
    public ApiResponse<List<DispositionState>> list(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(dispositionStateService.list(tenantId));
    }

    public record CreateDispositionStateRequest(@NotBlank String code, @NotBlank String name,
                                                @NotNull DispositionState.ActionType actionType,
                                                @NotNull DispositionState.TargetPart targetPart,
                                                String billingAction, boolean destinationRequired,
                                                int sortOrder) {
    }

    @PostMapping
    public ApiResponse<DispositionState> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @Valid @RequestBody CreateDispositionStateRequest req) {
        return ApiResponse.ok(dispositionStateService.create(tenantId, req.code(), req.name(), req.actionType(),
                req.targetPart(), req.billingAction(), req.destinationRequired(), req.sortOrder(), "wms-operator"));
    }

    public record UpdateDispositionStateRequest(String name, String billingAction,
                                                Boolean destinationRequired, Integer sortOrder,
                                                Boolean enabled) {
    }

    @PutMapping("/{id}")
    public ApiResponse<DispositionState> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @PathVariable Long id,
                                                @Valid @RequestBody UpdateDispositionStateRequest req) {
        return ApiResponse.ok(dispositionStateService.update(tenantId, id, req.name(), req.billingAction(),
                req.destinationRequired(), req.sortOrder(), req.enabled(), "wms-operator"));
    }
}
