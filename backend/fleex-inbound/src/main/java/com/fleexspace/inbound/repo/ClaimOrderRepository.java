package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.ClaimOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ClaimOrderRepository extends JpaRepository<ClaimOrder, Long> {

    Optional<ClaimOrder> findByTenantIdAndId(Long tenantId, Long id);

    List<ClaimOrder> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<ClaimOrder> findByTenantIdAndStatus(Long tenantId, ClaimOrder.Status status);

    /** 深挖十六轮：同仓同跟踪号活跃单查重（跟踪号归一小写去空格后比对）。 */
    @Query("select c from ClaimOrder c where c.tenantId = :tenantId and c.warehouseId = :warehouseId"
            + " and lower(trim(c.trackingNo)) = :normalizedTrackingNo and c.status in :statuses")
    List<ClaimOrder> findActiveByWarehouseAndTrackingNo(@Param("tenantId") Long tenantId,
            @Param("warehouseId") Long warehouseId,
            @Param("normalizedTrackingNo") String normalizedTrackingNo,
            @Param("statuses") Collection<ClaimOrder.Status> statuses);

    /**
     * OMP 认领单列表（租户维度监管，盘点 A25）：status / customerId / warehouseId
     * 可选筛选（null = 不过滤），keywordPattern 为服务层组装的大小写不敏感 like
     * 模式（命中 docNo 或 trackingNo，null = 不过滤），按 id 降序服务端分页。
     * like 须带 escape '\\' 与服务层 escapeLike 配对（D-84-01：无 ESCAPE
     * 子句时转义反斜杠被当字面要求，含通配符的字面搜索返回空）。
     */
    @Query("select c from ClaimOrder c where c.tenantId = :tenantId"
            + " and (:status is null or c.status = :status)"
            + " and (:customerId is null or c.customerId = :customerId)"
            + " and (:warehouseId is null or c.warehouseId = :warehouseId)"
            + " and (:keywordPattern is null or lower(c.docNo) like :keywordPattern escape '\\'"
            + " or lower(c.trackingNo) like :keywordPattern escape '\\')"
            + " order by c.id desc")
    Page<ClaimOrder> pageForTenant(@Param("tenantId") Long tenantId,
                                   @Param("status") ClaimOrder.Status status,
                                   @Param("customerId") Long customerId,
                                   @Param("warehouseId") Long warehouseId,
                                   @Param("keywordPattern") String keywordPattern,
                                   Pageable pageable);

    /** 异常件队列汇集用（WMS 异常件处理后端包）：按仓 + 状态集取认领单。 */
    List<ClaimOrder> findByTenantIdAndWarehouseIdAndStatusIn(Long tenantId, Long warehouseId,
                                                             Collection<ClaimOrder.Status> statuses);

    /** 深挖十轮：单据状态机变更一律经悲观行锁取单串行化（查状态→改状态→落账同临界区）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from ClaimOrder e where e.tenantId = :tenantId and e.id = :id")
    Optional<ClaimOrder> findByTenantIdAndIdLocked(@Param("tenantId") Long tenantId, @Param("id") Long id);
}
