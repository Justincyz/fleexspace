package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.service.ProductService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
 * 主数据 REST 面补齐包（契约 OMP v1.0.13）续增产品审核动作面：approve / reject——
 * 审核是运营侧动作（服务层审计主体 EMPLOYEE），归 OMP；建/改/删/废弃/组合在 OMS 客户面。
 */
@RestController
@RequestMapping("/api/omp/products")
public class OmpProductController {

    private final ProductService productService;
    private final OmpActorResolver actorResolver;

    public OmpProductController(ProductService productService, OmpActorResolver actorResolver) {
        this.productService = productService;
        this.actorResolver = actorResolver;
    }

    public record RejectProductRequest(@NotBlank(message = "驳回原因不能为空") String reason) {
    }

    /** 产品目录：customerId 可选筛选（给出时客户不存在/跨租户回 404）。 */
    @GetMapping
    public ApiResponse<List<ProductService.ProductDirectoryEntry>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) Long customerId) {
        return ApiResponse.ok(productService.listDirectoryForTenant(tenantId, customerId));
    }

    /** 产品审核通过（TC-WP02-004）：仅待审核可通过，其余状态回 409 ILLEGAL_STATE_TRANSITION。 */
    @PostMapping("/{id}/approve")
    public ApiResponse<Product> approve(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestHeader(value = "Authorization", required = false) String authorization,
                                        @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(productService.approveProduct(tenantId, id, operator));
    }

    /** 产品审核驳回（TC-WP02-004）：原因必填（空回 400），驳回后状态与原因对 OMS 可见。 */
    @PostMapping("/{id}/reject")
    public ApiResponse<Product> reject(@RequestHeader("X-Tenant-Id") Long tenantId,
                                       @RequestHeader(value = "Authorization", required = false) String authorization,
                                       @PathVariable Long id,
                                       @Valid @RequestBody RejectProductRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(productService.rejectProduct(tenantId, id, req.reason(), operator));
    }
}
