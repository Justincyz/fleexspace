package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.OmsRole;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OmsRoleRepository extends JpaRepository<OmsRole, Long> {
    boolean existsByTenantIdAndCustomerIdAndName(Long tenantId, Long customerId, String name);

    java.util.List<OmsRole> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);
}
