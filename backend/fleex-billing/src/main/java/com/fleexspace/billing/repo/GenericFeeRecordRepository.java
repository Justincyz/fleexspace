package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.GenericFeeRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface GenericFeeRecordRepository extends JpaRepository<GenericFeeRecord, Long> {

    Optional<GenericFeeRecord> findByTenantIdAndId(Long tenantId, Long id);

    List<GenericFeeRecord> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);

    List<GenericFeeRecord> findByTenantIdAndCustomerIdAndStatusOrderByIdAsc(
            Long tenantId, Long customerId, GenericFeeRecord.Status status);

    /** 账单汇集候选：客户名下未出账、未挂账单的通用费用记录。 */
    List<GenericFeeRecord> findByTenantIdAndCustomerIdAndStatusAndBillIdIsNullOrderByIdAsc(
            Long tenantId, Long customerId, GenericFeeRecord.Status status);

    List<GenericFeeRecord> findByTenantIdAndBillIdOrderByIdAsc(Long tenantId, Long billId);
}
