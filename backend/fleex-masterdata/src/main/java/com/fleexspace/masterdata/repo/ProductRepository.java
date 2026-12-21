package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Product;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long> {
    boolean existsByTenantIdAndCustomerIdAndSku(Long tenantId, Long customerId, String sku);
    Optional<Product> findByTenantIdAndId(Long tenantId, Long id);
    List<Product> findByTenantIdAndBarcode(Long tenantId, String barcode);
    List<Product> findByTenantIdAndSku(Long tenantId, String sku);
    List<Product> findByTenantIdAndCustomerId(Long tenantId, Long customerId);
    /** 产品目录（租户维度）：按客户、SKU 升序稳定呈现 */
    List<Product> findByTenantIdOrderByCustomerIdAscSkuAsc(Long tenantId);
    /** 产品目录（仓库可见客户集合）：同上排序口径 */
    List<Product> findByTenantIdAndCustomerIdInOrderByCustomerIdAscSkuAsc(Long tenantId,
                                                                          Collection<Long> customerIds);

    // 首页汇总计数（WP-10 盘点 #4）
    long countByTenantIdAndStatus(Long tenantId, com.fleexspace.masterdata.domain.Product.Status status);
}
