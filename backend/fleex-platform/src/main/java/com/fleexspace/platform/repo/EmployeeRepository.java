package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.Employee;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface EmployeeRepository extends JpaRepository<Employee, Long> {
    Optional<Employee> findByTenantIdAndAccount(Long tenantId, String account);
    boolean existsByTenantIdAndAccount(Long tenantId, String account);
    List<Employee> findByTenantId(Long tenantId);
}
