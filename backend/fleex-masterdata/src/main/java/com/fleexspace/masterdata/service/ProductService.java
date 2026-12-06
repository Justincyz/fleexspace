package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 产品（WP-02）：SKU 客户内唯一；审核状态由客户免审开关决定初始值；
 * 审核通过是独立动作（待审核 → 已审核），已审核不可回退。
 */
@Service
public class ProductService {

    private final ProductRepository productRepository;
    private final CustomerService customerService;
    private final AuditService auditService;

    public ProductService(ProductRepository productRepository,
                          CustomerService customerService,
                          AuditService auditService) {
        this.productRepository = productRepository;
        this.customerService = customerService;
        this.auditService = auditService;
    }

    public record CreateProductCommand(String sku, String barcode, String name,
                                       BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                       BigDecimal weightKg, BigDecimal declaredPrice,
                                       String origin, String type) {
    }

    @Transactional
    public Product createProduct(Long tenantId, Long customerId, CreateProductCommand cmd, String operator) {
        Customer customer = customerService.getCustomer(tenantId, customerId);
        if (productRepository.existsByTenantIdAndCustomerIdAndSku(tenantId, customerId, cmd.sku())) {
            throw new BizException(ErrorCode.DUPLICATE_CODE,
                    "SKU 在该客户内已存在: " + cmd.sku());
        }
        Product p = new Product();
        p.setTenantId(tenantId);
        p.setCustomerId(customerId);
        p.setSku(cmd.sku());
        p.setBarcode(cmd.barcode());
        p.setName(cmd.name());
        p.setLengthCm(cmd.lengthCm());
        p.setWidthCm(cmd.widthCm());
        p.setHeightCm(cmd.heightCm());
        p.setWeightKg(cmd.weightKg());
        p.setDeclaredPrice(cmd.declaredPrice());
        p.setOrigin(cmd.origin());
        p.setType(cmd.type());
        // 免审客户直接已审核；非免审为待审核（规格 §4.2 / WP-02 验收）
        p.setStatus(customer.isProductReviewExempt() ? Product.Status.APPROVED : Product.Status.PENDING_REVIEW);
        p.setNewPending(true);
        p.setCreatedBy(operator);
        Product saved = productRepository.save(p);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "PRODUCT_CREATED",
                "Product", String.valueOf(saved.getId()), "sku=" + cmd.sku());
        return saved;
    }

    @Transactional
    public Product approveProduct(Long tenantId, Long productId, String operator) {
        Product p = productRepository.findByTenantIdAndId(tenantId, productId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "产品不存在: " + productId));
        if (p.getStatus() != Product.Status.PENDING_REVIEW) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有待审核产品可审核通过，当前状态: " + p.getStatus());
        }
        p.setStatus(Product.Status.APPROVED);
        p.setUpdatedBy(operator);
        return productRepository.save(p);
    }

    @Transactional(readOnly = true)
    public List<Product> listByCustomer(Long tenantId, Long customerId) {
        return productRepository.findByTenantIdAndCustomerId(tenantId, customerId);
    }
}
