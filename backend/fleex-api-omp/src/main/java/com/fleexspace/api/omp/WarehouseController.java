package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.service.WarehouseService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** OMP：仓库 / 库区 / 库位管理（WP-02）。租户由 X-Tenant-Id 头传入（骨架期，正式鉴权在 WP-01 后续包）。 */
@RestController
@RequestMapping("/api/omp")
public class WarehouseController {

    private final WarehouseService warehouseService;
    private final OmpActorResolver actorResolver;

    public WarehouseController(WarehouseService warehouseService, OmpActorResolver actorResolver) {
        this.warehouseService = warehouseService;
        this.actorResolver = actorResolver;
    }

    public record CreateWarehouseRequest(@NotBlank(message = "仓库编码不能为空") String code, @NotBlank(message = "仓库名称不能为空") String name,
                                         @NotBlank(message = "结算币种不能为空") String currency, @NotBlank(message = "仓库时区不能为空") String timezone,
                                         String address) {
    }

    public record UpdateWarehouseRequest(String code, String name, String currency,
                                         String timezone, String address, Boolean enabled) {
    }

    public record CreateZoneRequest(@NotBlank(message = "库区编码不能为空") String code, Zone.ZoneType type) {
    }

    public record CreateLocationRequest(@NotBlank(message = "库位编码不能为空") String code, boolean systemVirtual) {
    }

    @PostMapping("/warehouses")
    public ApiResponse<Warehouse> createWarehouse(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @Valid @RequestBody CreateWarehouseRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(warehouseService.createWarehouse(tenantId, req.code(), req.name(),
                req.currency(), req.timezone(), req.address(), operator));
    }

    @PutMapping("/warehouses/{id}")
    public ApiResponse<Warehouse> updateWarehouse(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable Long id,
                                                  @Valid @RequestBody UpdateWarehouseRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(warehouseService.updateWarehouse(tenantId, id, req.code(), req.name(),
                req.currency(), req.timezone(), req.address(), req.enabled(), operator));
    }

    @GetMapping("/warehouses")
    public ApiResponse<List<Warehouse>> listWarehouses(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(warehouseService.listWarehouses(tenantId));
    }

    /**
     * 业务下拉数据源（TC-WP02-001，主数据 REST 面补齐包）：仅启用仓——停用仓不进
     * 业务下拉；全量（含停用）走上方列表面。OMS 建单页同源面在 OMS 契约 v1.0.13。
     */
    @GetMapping("/warehouses/business")
    public ApiResponse<List<Warehouse>> listBusinessWarehouses(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(warehouseService.listBusinessWarehouses(tenantId));
    }

    /** 删除库区（TC-WP02-009）：系统虚拟库区回 400 SYSTEM_OBJECT_PROTECTED（服务层口径，全局异常映射实测 400）。 */
    @DeleteMapping("/zones/{zoneId}")
    public ApiResponse<Void> deleteZone(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestHeader(value = "Authorization", required = false) String authorization,
                                        @PathVariable Long zoneId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        warehouseService.deleteZone(tenantId, zoneId, operator);
        return ApiResponse.ok(null);
    }

    /** 删除库位（TC-WP02-009）：系统虚拟库位回 400 SYSTEM_OBJECT_PROTECTED（服务层口径，全局异常映射实测 400）。 */
    @DeleteMapping("/locations/{locationId}")
    public ApiResponse<Void> deleteLocation(@RequestHeader("X-Tenant-Id") Long tenantId,
                                            @RequestHeader(value = "Authorization", required = false) String authorization,
                                            @PathVariable Long locationId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        warehouseService.deleteLocation(tenantId, locationId, operator);
        return ApiResponse.ok(null);
    }

    /**
     * 业务可选库位（TC-WP02-009）：排除系统虚拟库位——虚拟位是异常/暂存落点，
     * 只能由系统流程写入，不得被业务单据误选；全量目录（含虚拟位）走既有列表面。
     */
    @GetMapping("/zones/{zoneId}/locations/business")
    public ApiResponse<List<Location>> listLocationsForBusiness(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                @PathVariable Long zoneId) {
        return ApiResponse.ok(warehouseService.listLocationsForBusiness(tenantId, zoneId));
    }

    @PostMapping("/warehouses/{warehouseId}/zones")
    public ApiResponse<Zone> createZone(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestHeader(value = "Authorization", required = false) String authorization,
                                        @PathVariable Long warehouseId,
                                        @Valid @RequestBody CreateZoneRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(warehouseService.createZone(tenantId, warehouseId, req.code(), req.type(), operator));
    }

    @GetMapping("/warehouses/{warehouseId}/zones")
    public ApiResponse<List<Zone>> listZones(@RequestHeader("X-Tenant-Id") Long tenantId,
                                             @PathVariable Long warehouseId) {
        return ApiResponse.ok(warehouseService.listZones(tenantId, warehouseId));
    }

    @PostMapping("/zones/{zoneId}/locations")
    public ApiResponse<Location> createLocation(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @PathVariable Long zoneId,
                                                @Valid @RequestBody CreateLocationRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(warehouseService.createLocation(tenantId, zoneId, req.code(), req.systemVirtual(), operator));
    }

    @GetMapping("/zones/{zoneId}/locations")
    public ApiResponse<List<Location>> listLocations(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @PathVariable Long zoneId) {
        return ApiResponse.ok(warehouseService.listLocations(tenantId, zoneId));
    }
}
