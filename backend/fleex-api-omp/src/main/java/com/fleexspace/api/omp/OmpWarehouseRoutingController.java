package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.outbound.domain.CarrierZoneRule;
import com.fleexspace.outbound.service.WarehouseRoutingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMP 多仓选仓配置面（决策 D0018 / 规格 §5.9，权限挂点 OMP-6.4 物流优选）：
 * 按客户选仓配置（策略开关/比较承运商/仓库优先级）与承运商 zone 表
 * 维护/导入（仓 × 承运商 × 邮编段 → zone）。第一阶段只做美国订单选仓。
 */
@RestController
@RequestMapping("/api/omp/warehouse-routing")
public class OmpWarehouseRoutingController {

    private final WarehouseRoutingService routingService;
    private final OmpActorResolver actorResolver;

    public OmpWarehouseRoutingController(WarehouseRoutingService routingService,
                                         OmpActorResolver actorResolver) {
        this.routingService = routingService;
        this.actorResolver = actorResolver;
    }

    private OmpActorResolver.Actor actor(Long tenantId, String authorization) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-6.4"), "无物流优选（选仓配置）权限");
        return actor;
    }

    public record SaveConfigRequest(@NotNull Boolean enabled, @NotBlank String carrierCode,
                                    List<Long> priorityWarehouseIds) {
    }

    @GetMapping("/config")
    public ApiResponse<WarehouseRoutingService.ConfigView> config(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam Long customerId) {
        actor(tenantId, authorization);
        return ApiResponse.ok(routingService.getConfig(tenantId, customerId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "该客户未配置选仓策略: " + customerId)));
    }

    @PutMapping("/config")
    public ApiResponse<WarehouseRoutingService.ConfigView> saveConfig(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam Long customerId,
            @Valid @RequestBody SaveConfigRequest request) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(routingService.saveConfig(tenantId, customerId,
                new WarehouseRoutingService.ConfigCommand(request.enabled(), request.carrierCode(),
                        request.priorityWarehouseIds()), actor.account()));
    }

    public record ZoneView(Long id, Long warehouseId, String carrierCode,
                           String zipFrom, String zipTo, int zone) {
        static ZoneView of(CarrierZoneRule r) {
            return new ZoneView(r.getId(), r.getWarehouseId(), r.getCarrierCode(),
                    r.getZipFrom(), r.getZipTo(), r.getZone());
        }
    }

    @GetMapping("/zones")
    public ApiResponse<List<ZoneView>> zones(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam Long warehouseId, @RequestParam String carrierCode) {
        actor(tenantId, authorization);
        return ApiResponse.ok(routingService.listZones(tenantId, warehouseId, carrierCode)
                .stream().map(ZoneView::of).toList());
    }

    public record UpsertZoneRequest(@NotNull Long warehouseId, @NotBlank String carrierCode,
                                    @NotBlank String zipFrom, @NotBlank String zipTo, int zone) {
    }

    @PostMapping("/zones")
    public ApiResponse<ZoneView> upsertZone(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody UpsertZoneRequest request) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(ZoneView.of(routingService.upsertZone(tenantId,
                new WarehouseRoutingService.ZoneCommand(request.warehouseId(), request.carrierCode(),
                        request.zipFrom(), request.zipTo(), request.zone()), actor.account())));
    }

    public record ImportZonesRequest(@NotNull Long warehouseId, @NotBlank String carrierCode,
                                     @NotNull List<WarehouseRoutingService.ZoneRow> rows) {
    }

    public record ImportResult(int imported) {
    }

    /** zone 表整表导入（同仓同承运商替换，全行校验后落库）。 */
    @PostMapping("/zones/import")
    public ApiResponse<ImportResult> importZones(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody ImportZonesRequest request) {
        var actor = actor(tenantId, authorization);
        return ApiResponse.ok(new ImportResult(routingService.importZones(tenantId,
                request.warehouseId(), request.carrierCode(), request.rows(), actor.account())));
    }
}
