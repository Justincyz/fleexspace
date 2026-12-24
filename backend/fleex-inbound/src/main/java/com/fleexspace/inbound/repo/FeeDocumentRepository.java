package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.FeeDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface FeeDocumentRepository extends JpaRepository<FeeDocument, Long> {

    Optional<FeeDocument> findByTenantIdAndId(Long tenantId, Long id);

    /** 出账汇集行锁（深挖六轮）：生成账单先锁费用单再查状态，防并发双汇集重复过账。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from FeeDocument f where f.tenantId = :tenantId and f.id = :id")
    Optional<FeeDocument> findByTenantIdAndIdForUpdate(@Param("tenantId") Long tenantId, @Param("id") Long id);

    /** 通用费用记录关联单据存在性校验（D0003）。 */
    Optional<FeeDocument> findByTenantIdAndDocNo(Long tenantId, String docNo);

    List<FeeDocument> findByTenantIdAndSourceTypeAndSourceId(Long tenantId, FeeDocument.SourceType sourceType,
                                                             Long sourceId);

    Optional<FeeDocument> findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(
            Long tenantId, FeeDocument.SourceType sourceType, Long sourceId, String sourceRef);

    /** 账单汇集候选（WP-09）：客户名下已计费、未出账的费用单（含日结仓租单）。 */
    List<FeeDocument> findByTenantIdAndCustomerIdAndStatusAndBillIdIsNullOrderByIdAsc(
            Long tenantId, Long customerId, FeeDocument.Status status);

    /** 账单内含费用单（汇集/废弃回滚/导出明细同源）。 */
    List<FeeDocument> findByTenantIdAndBillIdOrderByIdAsc(Long tenantId, Long billId);

    /** 客户费用单列表（WP-10 REST 查询入口：OMP 监管与 OMS 客户自查同源）。 */
    List<FeeDocument> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);

    /**
     * 首页区间费用卡（WP-10 盘点 #7）：按 businessDate 落区间、逐币种汇总。
     * settled=false 为已产生（totalAmount）；settled=true 为已结算/已出账
     * （totalAmount 账单总额口径，含手动调整额——深挖十六轮）。状态集由服务层按口径下发。
     */
    @Query("select f.currency, sum(case when :settled = true"
            + " then f.totalAmount else f.totalAmount end), count(f)" // 深挖十六轮：已结算含手动调整额，取 totalAmount
            + " from FeeDocument f"
            + " where f.tenantId = :tenantId"
            + " and (:customerId is null or f.customerId = :customerId)"
            + " and (:restrictWarehouses = false or f.warehouseId in :warehouseIds)"
            + " and f.status in :statuses and f.currency is not null"
            + " and f.businessDate >= :from and f.businessDate <= :to"
            + " group by f.currency")
    List<Object[]> homeRangeFeesByCurrency(@Param("tenantId") Long tenantId,
                                           @Param("customerId") Long customerId,
                                           @Param("restrictWarehouses") boolean restrictWarehouses,
                                           @Param("warehouseIds") java.util.Collection<Long> warehouseIds,
                                           @Param("statuses") java.util.Collection<FeeDocument.Status> statuses,
                                           @Param("settled") boolean settled,
                                           @Param("from") java.time.LocalDate from,
                                           @Param("to") java.time.LocalDate to);
}
