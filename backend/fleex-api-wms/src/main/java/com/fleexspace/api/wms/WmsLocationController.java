package com.fleexspace.api.wms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.service.WarehouseService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * WMS：库位目录（目录/列表端点补齐包，契约 WMS v1.0.12）——按仓只读目录，
 * 供各页把数值 locationId 解析为库位代码呈现（异常队列、库存行等页此前只能呈现数值 ID）。
 * 含系统虚拟库位（异常落点 Virtual_Location 也须能回显代码），以 systemVirtual 标记区分；
 * 库位维护（建/删/业务可选口径）在 OMP WarehouseController 与 WarehouseService 既有口径内。
 */
@RestController
@RequestMapping("/api/wms/locations")
public class WmsLocationController {

    private final WarehouseService warehouseService;

    public WmsLocationController(WarehouseService warehouseService) {
        this.warehouseService = warehouseService;
    }

    /** 库位目录：warehouseId 必填；仓库不存在/跨租户回 404。 */
    @GetMapping
    public ApiResponse<List<WarehouseService.LocationDirectoryEntry>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId) {
        return ApiResponse.ok(warehouseService.listLocationDirectory(tenantId, warehouseId));
    }

    /**
     * 业务可选库位（TC-WP02-009，WMS 作业选位面，主数据 REST 面补齐包，契约 WMS v1.0.15）：
     * 排除系统虚拟库位——虚拟位只由系统流程写入（异常落点），作业面不得误选；
     * 与上方全量目录（含虚拟位、供 id→code 解析）分工不同。zoneId 必填。
     */
    @GetMapping("/business")
    public ApiResponse<List<Location>> business(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long zoneId) {
        return ApiResponse.ok(warehouseService.listLocationsForBusiness(tenantId, zoneId));
    }
}
