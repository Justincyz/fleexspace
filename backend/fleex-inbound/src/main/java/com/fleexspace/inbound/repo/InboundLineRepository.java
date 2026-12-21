package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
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

public interface InboundLineRepository extends JpaRepository<InboundLine, Long> {

    Optional<InboundLine> findByTenantIdAndId(Long tenantId, Long id);

    List<InboundLine> findByTenantIdAndInboundOrderId(Long tenantId, Long inboundOrderId);

    /** 深挖十轮：收货持单行锁后行锁取行（刷新一级缓存旧值，防实收量丢失更新）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from InboundLine e where e.tenantId = :tenantId and e.inboundOrderId = :inboundOrderId order by e.id asc")
    List<InboundLine> findByTenantIdAndInboundOrderIdLocked(@Param("tenantId") Long tenantId,
                                                           @Param("inboundOrderId") Long inboundOrderId);

    /**
     * 在途总量聚合（D-53-01，规格 §6.1 单据口径）：逐行
     * max(0, 预报 − 实收) + (实收 − 已上架)，超收行已预报未收货分量钳制为 0
     * 不得抵消他行在途（QA 第 5 轮 S3-1）；状态集由服务层传入
     * （SUBMITTED / RECEIVING / RECEIVED / PUTAWAY_IN_PROGRESS）。
     */
    @Query("select coalesce(sum(case when l.forecastQty > l.receivedQty"
            + " then l.forecastQty - l.receivedQty else 0 end"
            + " + (l.receivedQty - l.putawayQty)), 0)"
            + " from InboundLine l, InboundOrder o"
            + " where o.id = l.inboundOrderId and o.tenantId = :tenantId and l.tenantId = :tenantId"
            + " and o.customerId = :customerId and o.status in :statuses")
    long sumInTransitQtyByCustomer(@Param("tenantId") Long tenantId,
                                   @Param("customerId") Long customerId,
                                   @Param("statuses") Collection<InboundOrder.Status> statuses);

    /** 在途总量聚合（指定仓库集合内，账号仓库范围收窄口径 TC-WP01-004）。 */
    @Query("select coalesce(sum(case when l.forecastQty > l.receivedQty"
            + " then l.forecastQty - l.receivedQty else 0 end"
            + " + (l.receivedQty - l.putawayQty)), 0)"
            + " from InboundLine l, InboundOrder o"
            + " where o.id = l.inboundOrderId and o.tenantId = :tenantId and l.tenantId = :tenantId"
            + " and o.customerId = :customerId and o.status in :statuses"
            + " and o.warehouseId in :warehouseIds")
    long sumInTransitQtyByCustomerAndWarehouses(@Param("tenantId") Long tenantId,
                                                @Param("customerId") Long customerId,
                                                @Param("statuses") Collection<InboundOrder.Status> statuses,
                                                @Param("warehouseIds") Collection<Long> warehouseIds);
}
