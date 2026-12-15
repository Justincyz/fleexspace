package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.EmployeeCustomerBinding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EmployeeCustomerBindingRepository extends JpaRepository<EmployeeCustomerBinding, Long> {
    Optional<EmployeeCustomerBinding> findByTenantIdAndCustomerId(Long tenantId, Long customerId);

    List<EmployeeCustomerBinding> findByTenantId(Long tenantId);

    List<EmployeeCustomerBinding> findByTenantIdAndEmployeeIdOrderByCustomerIdAsc(Long tenantId, Long employeeId);

    List<EmployeeCustomerBinding> findByTenantIdAndEmployeeIdIn(Long tenantId, Collection<Long> employeeIds);

    long countByTenantIdAndEmployeeId(Long tenantId, Long employeeId);

    /** 绑定清单本页批量装配（盘点 A7）：只取本页客户的绑定行。 */
    List<EmployeeCustomerBinding> findByTenantIdAndCustomerIdIn(Long tenantId,
                                                                Collection<Long> customerIds);

    /** 已绑定客户 id 集（盘点 A7 未绑定筛选）：只投影 id，不装配实体。 */
    @Query("select b.customerId from EmployeeCustomerBinding b where b.tenantId = :tenantId")
    List<Long> findBoundCustomerIdsByTenantId(@Param("tenantId") Long tenantId);
}
