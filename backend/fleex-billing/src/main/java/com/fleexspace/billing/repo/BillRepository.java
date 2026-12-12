package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.Bill;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BillRepository extends JpaRepository<Bill, Long> {

    Optional<Bill> findByTenantIdAndId(Long tenantId, Long id);

    /** 通用费用记录关联单据存在性校验（D0003）。 */
    Optional<Bill> findByTenantIdAndDocNo(Long tenantId, String docNo);

    List<Bill> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);

    List<Bill> findByTenantIdAndCustomerIdAndStatusNotOrderByIdAsc(Long tenantId, Long customerId, Bill.Status status);
}
