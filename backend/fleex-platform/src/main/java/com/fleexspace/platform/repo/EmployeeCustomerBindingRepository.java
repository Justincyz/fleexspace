package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.EmployeeCustomerBinding;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EmployeeCustomerBindingRepository extends JpaRepository<EmployeeCustomerBinding, Long> {
    Optional<EmployeeCustomerBinding> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<EmployeeCustomerBinding> findByTenantId(Long tenantId);

    List<EmployeeCustomerBinding> findByTenantIdAndEmployeeIdOrderByCustomerIdAsc(Long tenantId, Long employeeId);

    List<EmployeeCustomerBinding> findByTenantIdAndEmployeeIdIn(Long tenantId, Collection<Long> employeeIds);

    long countByTenantIdAndEmployeeId(Long tenantId, Long employeeId);
}
