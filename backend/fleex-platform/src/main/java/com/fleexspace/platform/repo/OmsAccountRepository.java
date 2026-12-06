package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.OmsAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OmsAccountRepository extends JpaRepository<OmsAccount, Long> {
    Optional<OmsAccount> findByTenantIdAndAccount(Long tenantId, String account);
    boolean existsByTenantIdAndAccount(Long tenantId, String account);
    List<OmsAccount> findByTenantIdAndCustomerId(Long tenantId, Long customerId);
    Optional<OmsAccount> findByTenantIdAndCustomerIdAndType(Long tenantId, Long customerId, OmsAccount.Type type);
}
