package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.ProductComponent;
import com.fleexspace.masterdata.repo.ProductComponentRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 产品（WP-02）：SKU 客户内唯一；审核状态由客户免审开关决定初始值；
 * 审核：待审核 → 已审核 / 已驳回（驳回原因必填、OMS 可见，TC-WP02-004），已审核不可回退；
 * 长宽高与重量为必填主数据，缺失逐项报错定位（TC-WP02-006）；
 * 被引用产品不可删除、仅可废弃（TC-WP02-003）；组合产品按子件展开（TC-WP02-005）。
 */
@Service
public class ProductService {

    private final ProductRepository productRepository;
    private final ProductComponentRepository componentRepository;
    private final CustomerService customerService;
    private final WarehouseService warehouseService;
    private final AuditService auditService;
    private final ObjectProvider<ProductReferenceChecker> referenceChecker;

    public ProductService(ProductRepository productRepository,
                          ProductComponentRepository componentRepository,
                          CustomerService customerService,
                          WarehouseService warehouseService,
                          AuditService auditService,
                          ObjectProvider<ProductReferenceChecker> referenceChecker) {
        this.productRepository = productRepository;
        this.componentRepository = componentRepository;
        this.customerService = customerService;
        this.warehouseService = warehouseService;
        this.auditService = auditService;
        this.referenceChecker = referenceChecker;
    }

    public record CreateProductCommand(String sku, String barcode, String name,
                                       BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                       BigDecimal weightKg, BigDecimal declaredPrice,
                                       String origin, String type) {
    }

    /** 产品尺寸重量必填校验（TC-WP02-006）：缺失字段逐项点名，不整单静默失败。 */
    private void assertDimensionsPresent(CreateProductCommand cmd) {
        List<String> missing = new ArrayList<>();
        if (cmd.lengthCm() == null || cmd.lengthCm().signum() <= 0) {
            missing.add("lengthCm（长）");
        }
        if (cmd.widthCm() == null || cmd.widthCm().signum() <= 0) {
            missing.add("widthCm（宽）");
        }
        if (cmd.heightCm() == null || cmd.heightCm().signum() <= 0) {
            missing.add("heightCm（高）");
        }
        if (cmd.weightKg() == null || cmd.weightKg().signum() <= 0) {
            missing.add("weightKg（重量）");
        }
        if (!missing.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "产品尺寸重量为必填主数据，缺失: " + String.join(", ", missing));
        }
    }

    @Transactional
    public Product createProduct(Long tenantId, Long customerId, CreateProductCommand cmd, String operator) {
        Customer customer = customerService.getCustomer(tenantId, customerId);
        assertDimensionsPresent(cmd);
        if (productRepository.existsByTenantIdAndCustomerIdAndSku(tenantId, customerId, cmd.sku())) {
            throw new BizException(ErrorCode.DUPLICATE_CODE,
                    "SKU 在该客户内已存在: " + cmd.sku());
        }
        Product p = buildProduct(tenantId, customer, cmd, Product.Kind.NORMAL);
        p.setCreatedBy(operator);
        Product saved = productRepository.save(p);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "PRODUCT_CREATED",
                "Product", String.valueOf(saved.getId()), "sku=" + cmd.sku());
        return saved;
    }

    private Product buildProduct(Long tenantId, Customer customer, CreateProductCommand cmd, Product.Kind kind) {
        Product p = new Product();
        p.setTenantId(tenantId);
        p.setCustomerId(customer.getId());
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
        p.setKind(kind);
        // 免审客户直接已审核；非免审为待审核（规格 §4.2 / WP-02 验收）
        p.setStatus(customer.isProductReviewExempt() ? Product.Status.APPROVED : Product.Status.PENDING_REVIEW);
        p.setNewPending(true);
        return p;
    }

    /**
     * 更新产品：改 SKU 撞同客户已有 SKU 时拦截并回显原值（TC-WP02-003「重复码保存拦截」）；
     * 尺寸重量仍必填（与创建同一口径）。
     */
    @Transactional
    public Product updateProduct(Long tenantId, Long productId, CreateProductCommand cmd, String operator) {
        Product p = getProduct(tenantId, productId);
        assertDimensionsPresent(cmd);
        // 深挖二十轮：产品更新（SKU/条码/尺寸重量/申报价，直接影响计费）此前零审计
        String prevSku = p.getSku();
        if (!p.getSku().equals(cmd.sku())
                && productRepository.existsByTenantIdAndCustomerIdAndSku(tenantId, p.getCustomerId(), cmd.sku())) {
            throw new BizException(ErrorCode.DUPLICATE_CODE,
                    "SKU 在该客户内已存在: " + cmd.sku());
        }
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
        p.setUpdatedBy(operator);
        Product saved = productRepository.save(p);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "PRODUCT_UPDATED",
                "Product", String.valueOf(productId),
                "customerId=" + p.getCustomerId() + " sku=" + prevSku + "->" + cmd.sku());
        return saved;
    }

    @Transactional
    public Product approveProduct(Long tenantId, Long productId, String operator) {
        Product p = getProduct(tenantId, productId);
        if (p.getStatus() != Product.Status.PENDING_REVIEW) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有待审核产品可审核通过，当前状态: " + p.getStatus());
        }
        p.setStatus(Product.Status.APPROVED);
        p.setReviewReason(null);
        p.setUpdatedBy(operator);
        Product saved = productRepository.save(p);
        auditService.record(tenantId, "EMPLOYEE", operator, "PRODUCT_APPROVED",
                "Product", String.valueOf(productId), "sku=" + p.getSku());
        return saved;
    }

    /**
     * 审核驳回（TC-WP02-004）：只能从待审核出发；原因必填（空 → 校验失败）；
     * 驳回后状态与原因对 OMS 可见（getProduct / listByCustomer 即含），且不得被入库单引用。
     */
    @Transactional
    public Product rejectProduct(Long tenantId, Long productId, String reason, String operator) {
        if (reason == null || reason.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "驳回原因不能为空");
        }
        Product p = getProduct(tenantId, productId);
        if (p.getStatus() != Product.Status.PENDING_REVIEW) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有待审核产品可驳回，当前状态: " + p.getStatus());
        }
        p.setStatus(Product.Status.REJECTED);
        p.setReviewReason(reason);
        p.setUpdatedBy(operator);
        Product saved = productRepository.save(p);
        auditService.record(tenantId, "EMPLOYEE", operator, "PRODUCT_REJECTED",
                "Product", String.valueOf(productId), "reason=" + reason);
        return saved;
    }

    /** 入库单产品下拉数据源：仅已审核且未废弃——驳回/待审核/废弃产品一律不出现（TC-WP02-004）。 */
    @Transactional(readOnly = true)
    public List<Product> listApprovableForInbound(Long tenantId, Long customerId) {
        return productRepository.findByTenantIdAndCustomerId(tenantId, customerId).stream()
                .filter(p -> p.getStatus() == Product.Status.APPROVED && !p.isRetired())
                .toList();
    }

    /**
     * 删除产品（TC-WP02-003）：被库存/单据引用 → 拦截（仅可废弃）；
     * 未被引用 → 物理删除。删除后同客户同 SKU 可再建（引用检查不通过时谈不上复用问题）。
     */
    @Transactional
    public void deleteProduct(Long tenantId, Long productId, String operator) {
        Product p = getProduct(tenantId, productId);
        ProductReferenceChecker checker = referenceChecker.getIfAvailable();
        if (checker != null && checker.isReferenced(tenantId, productId)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "产品已被单据/库存引用，不可删除，仅可废弃（停用）: " + p.getSku());
        }
        productRepository.delete(p);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "PRODUCT_DELETED",
                "Product", String.valueOf(productId), "sku=" + p.getSku());
    }

    /** 废弃（停用）/恢复：废弃后历史单据仍可查到该产品（listByCustomer 含废弃），新单据不可再引用。 */
    @Transactional
    public Product setRetired(Long tenantId, Long productId, boolean retired, String operator) {
        Product p = getProduct(tenantId, productId);
        p.setRetired(retired);
        p.setUpdatedBy(operator);
        Product saved = productRepository.save(p);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, retired ? "PRODUCT_RETIRED" : "PRODUCT_RESTORED",
                "Product", String.valueOf(productId), "sku=" + p.getSku());
        return saved;
    }

    // ---------------------------------------------------------------- 组合产品

    /** 子件定义：子件产品 id × 每件组合的用量。 */
    public record ComponentSpec(Long componentProductId, int qtyPerCombo) {
    }

    /**
     * 建组合产品（TC-WP02-005）：组合本体是一种产品主数据，子件必须是同客户的普通产品；
     * 组合本体不产生独立库存行（库存只落在子件上，口径见 Product.Kind 注释）。
     */
    @Transactional
    public Product createComboProduct(Long tenantId, Long customerId, CreateProductCommand cmd,
                                      List<ComponentSpec> components, String operator) {
        Customer customer = customerService.getCustomer(tenantId, customerId);
        assertDimensionsPresent(cmd);
        if (components == null || components.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "组合产品必须至少包含一个子件");
        }
        if (productRepository.existsByTenantIdAndCustomerIdAndSku(tenantId, customerId, cmd.sku())) {
            throw new BizException(ErrorCode.DUPLICATE_CODE,
                    "SKU 在该客户内已存在: " + cmd.sku());
        }
        Product combo = buildProduct(tenantId, customer, cmd, Product.Kind.COMBO);
        combo.setCreatedBy(operator);
        Product savedCombo = productRepository.save(combo);
        for (ComponentSpec spec : components) {
            Product component = getProduct(tenantId, spec.componentProductId());
            if (!component.getCustomerId().equals(customerId)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "子件必须属于同一客户: " + spec.componentProductId());
            }
            if (component.getKind() == Product.Kind.COMBO) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "组合产品不可再作子件（不做多层嵌套）: " + component.getSku());
            }
            if (spec.qtyPerCombo() <= 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "子件用量必须为正: " + component.getSku());
            }
            ProductComponent pc = new ProductComponent();
            pc.setTenantId(tenantId);
            pc.setComboProductId(savedCombo.getId());
            pc.setComponentProductId(component.getId());
            pc.setQtyPerCombo(spec.qtyPerCombo());
            pc.setCreatedBy(operator);
            componentRepository.save(pc);
        }
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "PRODUCT_COMBO_CREATED",
                "Product", String.valueOf(savedCombo.getId()), "sku=" + cmd.sku());
        return savedCombo;
    }

    /**
     * 组合展开：qty 件组合 → 子件产品 id → 所需子件总量。
     * 入库按组合登记、拣货按子件出库都以此为展开口径（TC-WP02-005）。
     * 普通产品展开为自身（恒等），便于调用方统一处理。
     */
    @Transactional(readOnly = true)
    public Map<Long, Integer> expand(Long tenantId, Long productId, int qty) {
        Product p = getProduct(tenantId, productId);
        Map<Long, Integer> out = new LinkedHashMap<>();
        if (p.getKind() != Product.Kind.COMBO) {
            out.put(productId, qty);
            return out;
        }
        for (ProductComponent pc : componentRepository.findByTenantIdAndComboProductId(tenantId, productId)) {
            out.merge(pc.getComponentProductId(), pc.getQtyPerCombo() * qty, Integer::sum);
        }
        return out;
    }

    @Transactional(readOnly = true)
    public Product getProduct(Long tenantId, Long productId) {
        return productRepository.findByTenantIdAndId(tenantId, productId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "产品不存在: " + productId));
    }

    /**
     * 客户范围读取（OMS 产品动作面守卫）：产品不属该客户时与不存在同回 NOT_FOUND——
     * 跨客户不泄露存在性（与既有 OMS 面范围守卫同口径）。
     */
    @Transactional(readOnly = true)
    public Product getProductForCustomer(Long tenantId, Long customerId, Long productId) {
        Product p = getProduct(tenantId, productId);
        if (!p.getCustomerId().equals(customerId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "产品不存在: " + productId);
        }
        return p;
    }

    @Transactional(readOnly = true)
    public List<Product> listByCustomer(Long tenantId, Long customerId) {
        return productRepository.findByTenantIdAndCustomerId(tenantId, customerId);
    }

    /**
     * 产品目录条目（目录/列表端点补齐包）：页面呈现所需的轻量字段——id / 客户归属 /
     * SKU / 条码 / 名称 / 审核状态 / 类型 / 废弃与新品待维护标记 / 尺寸重量
     * （lengthCm/widthCm/heightCm/weightKg，契约 WMS v1.0.28 / OMP v1.0.55
     * 新增，frontend/README §107 登记销项；未维护回 null 不造数）；其余主数据
     * 全量走既有产品端点，目录不复制全量实体口径。
     */
    public record ProductDirectoryEntry(Long id, Long customerId, String sku, String barcode, String name,
                                        Product.Status status, Product.Kind kind, boolean retired,
                                        boolean newPending,
                                        java.math.BigDecimal lengthCm, java.math.BigDecimal widthCm,
                                        java.math.BigDecimal heightCm, java.math.BigDecimal weightKg) {
        static ProductDirectoryEntry of(Product p) {
            return new ProductDirectoryEntry(p.getId(), p.getCustomerId(), p.getSku(), p.getBarcode(),
                    p.getName(), p.getStatus(), p.getKind(), p.isRetired(), p.isNewPending(),
                    p.getLengthCm(), p.getWidthCm(), p.getHeightCm(), p.getWeightKg());
        }
    }

    /**
     * 产品目录·OMP（租户维度）：customerId 可选筛选——给出时先验客户属本租户
     * （不存在/跨租户回 NOT_FOUND，与 getCustomer 同口径），不给则全租户产品。
     */
    @Transactional(readOnly = true)
    public List<ProductDirectoryEntry> listDirectoryForTenant(Long tenantId, Long customerId) {
        List<Product> products;
        if (customerId != null) {
            customerService.getCustomer(tenantId, customerId);
            products = productRepository.findByTenantIdAndCustomerId(tenantId, customerId);
        } else {
            products = productRepository.findByTenantIdOrderByCustomerIdAscSkuAsc(tenantId);
        }
        return products.stream().map(ProductDirectoryEntry::of).toList();
    }

    /**
     * 产品目录·WMS（按仓可见客户）：可见客户 = 客户的可用仓库集合（usableWarehouseIds）
     * 含该仓的未软删客户（与 OmsScopedStockService 的仓库范围口径同源）；仓库不存在/
     * 跨租户回 NOT_FOUND（getWarehouse 口径）。customerId 给出时若不在可见集合内，
     * 按范围外处理回空列（不泄露该客户在其他仓的存在性，与 WMS 列表端点同口径）。
     */
    @Transactional(readOnly = true)
    public List<ProductDirectoryEntry> listDirectoryForWarehouse(Long tenantId, Long warehouseId,
                                                                 Long customerId) {
        warehouseService.getWarehouse(tenantId, warehouseId);
        List<Long> visibleCustomerIds = customerService.listCustomers(tenantId).stream()
                .filter(c -> c.getUsableWarehouseIds() != null
                        && c.getUsableWarehouseIds().contains(warehouseId))
                .map(Customer::getId)
                .toList();
        if (customerId != null) {
            if (!visibleCustomerIds.contains(customerId)) {
                return List.of();
            }
            return productRepository.findByTenantIdAndCustomerId(tenantId, customerId).stream()
                    .map(ProductDirectoryEntry::of)
                    .toList();
        }
        if (visibleCustomerIds.isEmpty()) {
            return List.of();
        }
        return productRepository
                .findByTenantIdAndCustomerIdInOrderByCustomerIdAscSkuAsc(tenantId, visibleCustomerIds)
                .stream()
                .map(ProductDirectoryEntry::of)
                .toList();
    }
}
