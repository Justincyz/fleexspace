package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Customer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CustomerRepository extends JpaRepository<Customer, Long> {
    Optional<Customer> findByTenantIdAndCode(Long tenantId, String code);
    boolean existsByTenantIdAndAdminAccount(Long tenantId, String adminAccount);
    Optional<Customer> findByTenantIdAndId(Long tenantId, Long id);
    List<Customer> findByTenantId(Long tenantId);
    List<Customer> findByTenantIdAndStatusNot(Long tenantId, Customer.Status status);
}
