package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.CustomerCreditLimit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CustomerCreditLimitRepository extends JpaRepository<CustomerCreditLimit, Long> {

    Optional<CustomerCreditLimit> findByTenantIdAndCustomerIdAndCurrency(Long tenantId, Long customerId,
                                                                           String currency);

    List<CustomerCreditLimit> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<CustomerCreditLimit> findByTenantId(Long tenantId);
}
