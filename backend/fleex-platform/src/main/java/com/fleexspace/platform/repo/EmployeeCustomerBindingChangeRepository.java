package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.EmployeeCustomerBindingChange;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EmployeeCustomerBindingChangeRepository
        extends JpaRepository<EmployeeCustomerBindingChange, Long> {
    List<EmployeeCustomerBindingChange> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);

    List<EmployeeCustomerBindingChange> findByTenantIdAndTransferBatchNoOrderByIdAsc(
            Long tenantId, String transferBatchNo);
}
