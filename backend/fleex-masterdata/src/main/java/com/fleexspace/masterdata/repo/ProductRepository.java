package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Product;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long> {
    boolean existsByTenantIdAndCustomerIdAndSku(Long tenantId, Long customerId, String sku);
    Optional<Product> findByTenantIdAndId(Long tenantId, Long id);
    List<Product> findByTenantIdAndCustomerId(Long tenantId, Long customerId);
}
