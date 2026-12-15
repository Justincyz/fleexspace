package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.GenericFeeRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    /**
     * 首页区间费用卡（WP-10 盘点 #7）：通用费用按 businessDate 落区间、逐币种汇总；
     * 状态集由服务层按已产生/已结算口径下发（作废恒不计）。无仓库归属，WMS 当前仓不调用。
     */
    @Query("select r.currency, sum(r.amount), count(r) from GenericFeeRecord r"
            + " where r.tenantId = :tenantId"
            + " and (:customerId is null or r.customerId = :customerId)"
            + " and r.status in :statuses"
            + " and r.businessDate >= :from and r.businessDate <= :to"
            + " group by r.currency")
    List<Object[]> homeRangeFeesByCurrency(@Param("tenantId") Long tenantId,
                                           @Param("customerId") Long customerId,
                                           @Param("statuses") java.util.Collection<GenericFeeRecord.Status> statuses,
                                           @Param("from") java.time.LocalDate from,
                                           @Param("to") java.time.LocalDate to);
}
