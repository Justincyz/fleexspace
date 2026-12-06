package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.WarningEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface WarningEventRepository extends JpaRepository<WarningEvent, Long> {

    Optional<WarningEvent> findByTenantIdAndId(Long tenantId, Long id);

    List<WarningEvent> findByTenantIdAndHandledFalseOrderByCreatedAtAsc(Long tenantId);

    List<WarningEvent> findByTenantIdAndCustomerIdOrderByCreatedAtAsc(Long tenantId, Long customerId);

    /** 组合筛选（OMP 预警消息列表）：customerId / warningType / handled 均为可空，空即不筛。 */
    @Query("select e from WarningEvent e where e.tenantId = :tenantId "
            + "and (:customerId is null or e.customerId = :customerId) "
            + "and (:warningType is null or e.warningType = :warningType) "
            + "and (:handled is null or e.handled = :handled) "
            + "order by e.createdAt asc")
    List<WarningEvent> search(@Param("tenantId") Long tenantId,
                              @Param("customerId") Long customerId,
                              @Param("warningType") String warningType,
                              @Param("handled") Boolean handled);
}
