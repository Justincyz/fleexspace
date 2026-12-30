package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.WaveOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WaveOrderRepository extends JpaRepository<WaveOrder, Long> {

    Optional<WaveOrder> findByTenantIdAndId(Long tenantId, Long id);
    Optional<WaveOrder> findByTenantIdAndDocNo(Long tenantId, String docNo);
    List<WaveOrder> findByTenantIdAndWarehouseIdAndStatus(Long tenantId, Long warehouseId, WaveOrder.Status status);

    /** 深挖五十八轮（§176 登记接续）：PDA 任务队列分页下推，最老一批限量取数。 */
    List<WaveOrder> findByTenantIdAndWarehouseIdAndStatusOrderByCreatedAtAscIdAsc(
            Long tenantId, Long warehouseId, WaveOrder.Status status,
            org.springframework.data.domain.Pageable pageable);

    /** WMS 波次列表（契约 WMS v1.0.28）：按仓全量台账含空波次，id 降序。 */
    List<WaveOrder> findByTenantIdAndWarehouseIdOrderByIdDesc(Long tenantId, Long warehouseId);

    List<WaveOrder> findByTenantIdAndWarehouseIdAndStatusOrderByIdDesc(
            Long tenantId, Long warehouseId, WaveOrder.Status status);

    /** 预警超时扫描候选（波次单拣货超时）：指定状态集内、最近状态时间早于下界的波次。 */
    List<WaveOrder> findByTenantIdAndStatusInAndUpdatedAtBefore(
            Long tenantId, Collection<WaveOrder.Status> statuses, Instant updatedAtBefore);

    /** 列表视图批量回填波次代码用（一次查回整页订单所属波次，避免逐单 N+1）。 */
    List<WaveOrder> findByTenantIdAndIdIn(Long tenantId, Collection<Long> ids);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from WaveOrder e where e.tenantId = :tenantId and e.id = :id")
    Optional<WaveOrder> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
