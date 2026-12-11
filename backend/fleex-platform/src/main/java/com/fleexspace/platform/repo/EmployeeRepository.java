package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.Employee;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;

public interface EmployeeRepository extends JpaRepository<Employee, Long>, JpaSpecificationExecutor<Employee> {
    Optional<Employee> findByTenantIdAndAccount(Long tenantId, String account);
    boolean existsByTenantIdAndAccount(Long tenantId, String account);
    List<Employee> findByTenantId(Long tenantId);
    Optional<Employee> findByTenantIdAndId(Long tenantId, Long id);
    long countByTenantIdAndSuperiorEmployeeId(Long tenantId, Long superiorEmployeeId);
    List<Employee> findByTenantIdAndSuperiorEmployeeId(Long tenantId, Long superiorEmployeeId);
}
