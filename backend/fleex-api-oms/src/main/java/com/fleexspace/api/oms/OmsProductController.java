package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.service.ProductService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/** OMS：产品管理（WP-02）——客户侧建产品、查本客户产品。 */
@RestController
@RequestMapping("/api/oms/products")
public class OmsProductController {

    private final ProductService productService;

    public OmsProductController(ProductService productService) {
        this.productService = productService;
    }

    public record CreateProductRequest(@NotBlank String sku, String barcode, @NotBlank String name,
                                       BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                       BigDecimal weightKg, BigDecimal declaredPrice,
                                       String origin, String type) {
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
}
