package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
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
 * 契约 v1.0.17（异常件处置数据驱动化包）：状态集扩 EXCEPTION_PARCEL 适用面（异常件内置
 * 四态懒种子）——列表可按 scope 筛选、新增状态可指定 scope（缺省 RETURN_LINE），
 * 状态代码、落点动作、适用部分与适用面建后不可变。
 */
@RestController
@RequestMapping("/api/wms/disposition-states")
public class WmsDispositionStateController {

    private final DispositionStateService dispositionStateService;
    private final WmsActorResolver actorResolver;

    public WmsDispositionStateController(DispositionStateService dispositionStateService, WmsActorResolver actorResolver) {
        this.dispositionStateService = dispositionStateService;
        this.actorResolver = actorResolver;
    }

    @GetMapping
    public ApiResponse<List<DispositionState>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @org.springframework.web.bind.annotation.RequestParam(
                                                            required = false) DispositionState.Scope scope) {
        return ApiResponse.ok(dispositionStateService.list(tenantId, scope));
    }

    public record CreateDispositionStateRequest(@NotBlank(message = "处置状态编码不能为空") String code, @NotBlank(message = "处置状态名称不能为空") String name,
                                                @NotNull(message = "落点动作不能为空") DispositionState.ActionType actionType,
                                                @NotNull(message = "适用部位不能为空") DispositionState.TargetPart targetPart,
                                                DispositionState.Scope scope,
                                                String billingAction, boolean destinationRequired,
                                                int sortOrder) {
    }

    @PostMapping
    public ApiResponse<DispositionState> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @Valid @RequestBody CreateDispositionStateRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(dispositionStateService.create(tenantId, req.code(), req.name(), req.actionType(),
                req.targetPart(), req.scope(), req.billingAction(), req.destinationRequired(), req.sortOrder(),
                operator));
    }

    public record UpdateDispositionStateRequest(String name, String billingAction,
                                                Boolean destinationRequired, Integer sortOrder,
                                                Boolean enabled) {
    }

    @PutMapping("/{id}")
    public ApiResponse<DispositionState> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @PathVariable Long id,
                                                @Valid @RequestBody UpdateDispositionStateRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(dispositionStateService.update(tenantId, id, req.name(), req.billingAction(),
                req.destinationRequired(), req.sortOrder(), req.enabled(), operator));
    }
}
