package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.service.ProductService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * OMS：产品管理（WP-02）——客户侧建产品、查本客户产品。
 * 主数据 REST 面补齐包（契约 OMS v1.0.13）续增产品管理动作面（B9 缺口①）：
 * 改（TC-WP02-003 改码腿）/ 删（被引用拦截、仅可废弃）/ 废弃与恢复 / 组合产品建与展开
 * （TC-WP02-005）/ 入库可选产品面（TC-WP02-004）。客户动作归 OMS（服务层审计主体
 * OMS_ACCOUNT）；审核动作（approve/reject）在 OMP 运营面。按 id 的动作先过客户范围
 * 守卫（getProductForCustomer）：产品不属该客户回 404，不泄露存在性。
 */
@RestController
@RequestMapping("/api/oms/products")
public class OmsProductController {

    private final ProductService productService;

    public OmsProductController(ProductService productService) {
        this.productService = productService;
    }

    public record CreateProductRequest(@NotBlank(message = "SKU 不能为空") String sku, String barcode, @NotBlank(message = "产品名称不能为空") String name,
                                       BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                       BigDecimal weightKg, BigDecimal declaredPrice,
                                       String origin, String type) {
    }

    public record SetRetiredRequest(@NotNull(message = "停用状态不能为空") Boolean retired) {
    }

    public record ComponentRequest(@NotNull(message = "组件产品不能为空") Long componentProductId, @Positive(message = "每套组件数量必须大于 0") int qtyPerCombo) {
    }

    public record CreateComboProductRequest(@NotBlank(message = "SKU 不能为空") String sku, String barcode, @NotBlank(message = "产品名称不能为空") String name,
                                            BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                            BigDecimal weightKg, BigDecimal declaredPrice,
                                            String origin, String type,
                                            @NotEmpty(message = "组件明细不能为空") @Valid List<ComponentRequest> components) {
    }

    @PostMapping
    public ApiResponse<Product> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                       @RequestParam Long customerId,
                                       @RequestParam String account,
                                       @Valid @RequestBody CreateProductRequest req) {
        ProductService.CreateProductCommand cmd = new ProductService.CreateProductCommand(
                req.sku(), req.barcode(), req.name(), req.lengthCm(), req.widthCm(), req.heightCm(),
                req.weightKg(), req.declaredPrice(), req.origin(), req.type());
        return ApiResponse.ok(productService.createProduct(tenantId, customerId, cmd, account));
    }

    @GetMapping
    public ApiResponse<List<Product>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestParam Long customerId) {
        return ApiResponse.ok(productService.listByCustomer(tenantId, customerId));
    }

    /** 更新产品（TC-WP02-003 改码腿）：改 SKU 撞同客户已有 SKU 回 409 并回显原值口径。 */
    @PutMapping("/{id}")
    public ApiResponse<Product> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                       @PathVariable Long id,
                                       @RequestParam Long customerId,
                                       @RequestParam String account,
                                       @Valid @RequestBody CreateProductRequest req) {
        productService.getProductForCustomer(tenantId, customerId, id);
        ProductService.CreateProductCommand cmd = new ProductService.CreateProductCommand(
                req.sku(), req.barcode(), req.name(), req.lengthCm(), req.widthCm(), req.heightCm(),
                req.weightKg(), req.declaredPrice(), req.origin(), req.type());
        return ApiResponse.ok(productService.updateProduct(tenantId, id, cmd, account));
    }

    /** 删除产品（TC-WP02-003）：被单据/库存引用回 400 明示仅可废弃；未引用物理删除。 */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@RequestHeader("X-Tenant-Id") Long tenantId,
                                    @PathVariable Long id,
                                    @RequestParam Long customerId,
                                    @RequestParam String account) {
        productService.getProductForCustomer(tenantId, customerId, id);
        productService.deleteProduct(tenantId, id, account);
        return ApiResponse.ok(null);
    }

    /** 废弃（停用）/ 恢复（TC-WP02-003 停用腿）：废弃后新单据不可再引用，历史单据仍可查。 */
    @PostMapping("/{id}/retire")
    public ApiResponse<Product> setRetired(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @PathVariable Long id,
                                           @RequestParam Long customerId,
                                           @RequestParam String account,
                                           @Valid @RequestBody SetRetiredRequest req) {
        productService.getProductForCustomer(tenantId, customerId, id);
        return ApiResponse.ok(productService.setRetired(tenantId, id, req.retired(), account));
    }

    /** 建组合产品（TC-WP02-005）：子件须同客户普通产品，组合本体不产生独立库存行。 */
    @PostMapping("/combo")
    public ApiResponse<Product> createCombo(@RequestHeader("X-Tenant-Id") Long tenantId,
                                            @RequestParam Long customerId,
                                            @RequestParam String account,
                                            @Valid @RequestBody CreateComboProductRequest req) {
        ProductService.CreateProductCommand cmd = new ProductService.CreateProductCommand(
                req.sku(), req.barcode(), req.name(), req.lengthCm(), req.widthCm(), req.heightCm(),
                req.weightKg(), req.declaredPrice(), req.origin(), req.type());
        List<ProductService.ComponentSpec> components = req.components().stream()
                .map(c -> new ProductService.ComponentSpec(c.componentProductId(), c.qtyPerCombo()))
                .toList();
        return ApiResponse.ok(productService.createComboProduct(tenantId, customerId, cmd, components, account));
    }

    /** 组合展开（TC-WP02-005 消费面）：qty 件产品 → 子件产品 id → 所需总量；普通产品恒等展开。 */
    @GetMapping("/{id}/expand")
    public ApiResponse<Map<Long, Integer>> expand(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @PathVariable Long id,
                                                  @RequestParam Long customerId,
                                                  @RequestParam int qty) {
        productService.getProductForCustomer(tenantId, customerId, id);
        return ApiResponse.ok(productService.expand(tenantId, id, qty));
    }

    /** 入库可选产品面（TC-WP02-004）：仅已审核且未废弃——驳回/待审核/废弃一律不出现。 */
    @GetMapping("/approvable-for-inbound")
    public ApiResponse<List<Product>> approvableForInbound(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                           @RequestParam Long customerId) {
        return ApiResponse.ok(productService.listApprovableForInbound(tenantId, customerId));
    }
}
