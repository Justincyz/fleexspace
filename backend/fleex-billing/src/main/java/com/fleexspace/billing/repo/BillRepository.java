package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.Bill;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;


import java.util.List;
import java.util.Optional;

public interface BillRepository extends JpaRepository<Bill, Long> {

    Optional<Bill> findByTenantIdAndId(Long tenantId, Long id);

    /** 资金动作行锁（深挖六轮）：审核/确认/核销/废弃先锁账单再查状态，防并发重复冲回/超核销。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Bill b where b.tenantId = :tenantId and b.id = :id")
    Optional<Bill> findByTenantIdAndIdForUpdate(@Param("tenantId") Long tenantId, @Param("id") Long id);

    /** 通用费用记录关联单据存在性校验（D0003）。 */
    Optional<Bill> findByTenantIdAndDocNo(Long tenantId, String docNo);

    List<Bill> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);

    List<Bill> findByTenantIdAndCustomerIdAndStatusNotOrderByIdAsc(Long tenantId, Long customerId, Bill.Status status);
}
