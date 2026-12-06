package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Customer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CustomerRepository extends JpaRepository<Customer, Long> {
    /** 按代码查：不过滤软删——软删客户代码仍被占用（保留校验，TC-WP01-012） */
    Optional<Customer> findByTenantIdAndCode(Long tenantId, String code);
    boolean existsByTenantIdAndCode(Long tenantId, String code);
    boolean existsByTenantIdAndAdminAccount(Long tenantId, String adminAccount);
    Optional<Customer> findByTenantIdAndId(Long tenantId, Long id);
    List<Customer> findByTenantId(Long tenantId);
    /** 业务列表口径：排除软删 */
    List<Customer> findByTenantIdAndDeletedFalse(Long tenantId);
    List<Customer> findByTenantIdAndStatusNot(Long tenantId, Customer.Status status);
    /** WMS 筛选口径：排除软删 + 按状态过滤 */
    List<Customer> findByTenantIdAndDeletedFalseAndStatusNot(Long tenantId, Customer.Status status);
}
