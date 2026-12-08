package com.fleexspace.api.wms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.service.ProductService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * WMS：产品目录（目录/列表端点补齐包，契约 WMS v1.0.12）——按仓可见客户范围的只读目录，
 * 供收货/库存等页把数值 productId 解析为 SKU/名称呈现（此前 WMS 无产品目录端点，
 * 收货页 SKU 列只能如实呈现数值 ID）。可见客户 = 可用仓库集合含该仓的客户；
 * 范围外客户的产品不出现在目录内。
 */
@RestController
@RequestMapping("/api/wms/products")
public class WmsProductController {

    private final ProductService productService;

    public WmsProductController(ProductService productService) {
        this.productService = productService;
    }

    /** 产品目录：warehouseId 必填（定可见范围）；customerId 可选筛选，范围外回空列。 */
    @GetMapping
    public ApiResponse<List<ProductService.ProductDirectoryEntry>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) Long customerId) {
        return ApiResponse.ok(productService.listDirectoryForWarehouse(tenantId, warehouseId, customerId));
    }
}
