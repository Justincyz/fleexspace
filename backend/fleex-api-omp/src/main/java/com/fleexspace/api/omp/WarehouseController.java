package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.service.WarehouseService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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

    public WarehouseController(WarehouseService warehouseService) {
        this.warehouseService = warehouseService;
    }

    public record CreateWarehouseRequest(@NotBlank String code, @NotBlank String name,
                                         @NotBlank String currency, @NotBlank String timezone,
                                         String address) {
    }

    public record UpdateWarehouseRequest(String code, String name, String currency,
                                         String timezone, String address, Boolean enabled) {
    }

    public record CreateZoneRequest(@NotBlank String code, Zone.ZoneType type) {
    }

    public record CreateLocationRequest(@NotBlank String code, boolean systemVirtual) {
    }

    @PostMapping("/warehouses")
    public ApiResponse<Warehouse> createWarehouse(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @Valid @RequestBody CreateWarehouseRequest req) {
        return ApiResponse.ok(warehouseService.createWarehouse(tenantId, req.code(), req.name(),
                req.currency(), req.timezone(), req.address(), "omp-admin"));
    }

    @PutMapping("/warehouses/{id}")
    public ApiResponse<Warehouse> updateWarehouse(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @PathVariable Long id,
                                                  @Valid @RequestBody UpdateWarehouseRequest req) {
        return ApiResponse.ok(warehouseService.updateWarehouse(tenantId, id, req.code(), req.name(),
                req.currency(), req.timezone(), req.address(), req.enabled(), "omp-admin"));
    }

    @GetMapping("/warehouses")
    public ApiResponse<List<Warehouse>> listWarehouses(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(warehouseService.listWarehouses(tenantId));
    }

    @PostMapping("/warehouses/{warehouseId}/zones")
    public ApiResponse<Zone> createZone(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @PathVariable Long warehouseId,
                                        @Valid @RequestBody CreateZoneRequest req) {
        return ApiResponse.ok(warehouseService.createZone(tenantId, warehouseId, req.code(), req.type(), "omp-admin"));
    }

    @GetMapping("/warehouses/{warehouseId}/zones")
    public ApiResponse<List<Zone>> listZones(@RequestHeader("X-Tenant-Id") Long tenantId,
                                             @PathVariable Long warehouseId) {
        return ApiResponse.ok(warehouseService.listZones(tenantId, warehouseId));
    }

    @PostMapping("/zones/{zoneId}/locations")
    public ApiResponse<Location> createLocation(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @PathVariable Long zoneId,
                                                @Valid @RequestBody CreateLocationRequest req) {
        return ApiResponse.ok(warehouseService.createLocation(tenantId, zoneId, req.code(), req.systemVirtual(), "omp-admin"));
    }

    @GetMapping("/zones/{zoneId}/locations")
    public ApiResponse<List<Location>> listLocations(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @PathVariable Long zoneId) {
        return ApiResponse.ok(warehouseService.listLocations(tenantId, zoneId));
    }
}
