package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.CustomerCreditLimit;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CustomerCreditLimitRepository extends JpaRepository<CustomerCreditLimit, Long> {

    Optional<CustomerCreditLimit> findByTenantIdAndCustomerIdAndCurrency(Long tenantId, Long customerId,
                                                                           String currency);

    List<CustomerCreditLimit> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<CustomerCreditLimit> findByTenantId(Long tenantId);

    /** 深挖十四轮：授信到期清零行锁复检（调度双跑只清零计数一次）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from CustomerCreditLimit e where e.tenantId = :tenantId and e.id = :id")
    Optional<CustomerCreditLimit> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId,
                                                             @Param("id") Long id);
}
