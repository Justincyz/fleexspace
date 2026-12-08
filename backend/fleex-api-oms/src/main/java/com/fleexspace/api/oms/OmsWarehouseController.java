package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.service.WarehouseService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMS：仓库业务面（TC-WP02-001 业务下拉腿，主数据 REST 面补齐包，契约 OMS v1.0.13）——
 * 业务下拉数据源：仅启用仓（listBusinessWarehouses 服务层口径），供 OMS 建单页选仓；
 * 停用仓不进下拉，且建单服务端另有 WAREHOUSE_DISABLED 守卫（双保险）。
 * 全量仓库（含停用）查 OMP 列表面，本面不复制。
 */
@RestController
@RequestMapping("/api/oms/warehouses")
public class OmsWarehouseController {

    private final WarehouseService warehouseService;

    public OmsWarehouseController(WarehouseService warehouseService) {
        this.warehouseService = warehouseService;
    }

    @GetMapping("/business")
    public ApiResponse<List<Warehouse>> business(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(warehouseService.listBusinessWarehouses(tenantId));
    }
}
