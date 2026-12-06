package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.ProductComponent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ProductComponentRepository extends JpaRepository<ProductComponent, Long> {

    List<ProductComponent> findByTenantIdAndComboProductId(Long tenantId, Long comboProductId);
}
