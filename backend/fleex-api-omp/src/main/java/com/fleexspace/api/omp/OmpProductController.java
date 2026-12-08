package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.service.ProductService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMP：产品目录（目录/列表端点补齐包，契约 OMP v1.0.9）——租户维度只读目录，
 * 供各页把数值 productId 解析为 SKU/名称呈现（此前 OMP 无产品目录端点，
 * 库存汇总等页只能以数值 ID 输入/呈现）。产品全量主数据维护在 OMS 建品 + OMP 审核口径内，
 * 本端点不复制全量实体，只下发呈现所需轻量字段。
 */
@RestController
@RequestMapping("/api/omp/products")
public class OmpProductController {

    private final ProductService productService;

    public OmpProductController(ProductService productService) {
        this.productService = productService;
    }

    /** 产品目录：customerId 可选筛选（给出时客户不存在/跨租户回 404）。 */
    @GetMapping
    public ApiResponse<List<ProductService.ProductDirectoryEntry>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) Long customerId) {
        return ApiResponse.ok(productService.listDirectoryForTenant(tenantId, customerId));
    }
}
