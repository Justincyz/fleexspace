package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.Customer;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface CustomerRepository extends JpaRepository<Customer, Long> {
    /** 按代码查：不过滤软删——软删客户代码仍被占用（保留校验，TC-WP01-012） */
    Optional<Customer> findByTenantIdAndCode(Long tenantId, String code);
    boolean existsByTenantIdAndCode(Long tenantId, String code);
    boolean existsByTenantIdAndAdminAccount(Long tenantId, String adminAccount);
    Optional<Customer> findByTenantIdAndId(Long tenantId, Long id);

    /** 余额过账行锁（深挖 §118）：读-改-写余额须串行化，防并发扣费丢更新。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Customer c where c.tenantId = :tenantId and c.id = :id")
    Optional<Customer> findByTenantIdAndIdForUpdate(@Param("tenantId") Long tenantId, @Param("id") Long id);
    List<Customer> findByTenantId(Long tenantId);
    /** 业务列表口径：排除软删 */
    List<Customer> findByTenantIdAndDeletedFalse(Long tenantId);

    /** 服务端分页版（契约 OMP v1.0.4）：与列表版同口径（排除软删），分页下推数据库。 */
    Page<Customer> findByTenantIdAndDeletedFalse(Long tenantId, Pageable pageable);

    /** 绑定清单分页（盘点 A7）：按员工名下客户 id 集分页，软删不入清单。 */
    Page<Customer> findByTenantIdAndDeletedFalseAndIdIn(Long tenantId, Collection<Long> ids,
                                                        Pageable pageable);

    /** 绑定清单分页（盘点 A7）：未绑定客户 = 排除已绑定 id 集，软删不入清单。 */
    Page<Customer> findByTenantIdAndDeletedFalseAndIdNotIn(Long tenantId, Collection<Long> ids,
                                                           Pageable pageable);
    List<Customer> findByTenantIdAndStatusNot(Long tenantId, Customer.Status status);
    /** WMS 筛选口径：排除软删 + 按状态过滤 */
    List<Customer> findByTenantIdAndDeletedFalseAndStatusNot(Long tenantId, Customer.Status status);

    // 首页汇总计数（WP-10 盘点 #4）
    long countByTenantIdAndDeletedFalse(Long tenantId);
    long countByTenantIdAndDeletedFalseAndStatus(Long tenantId, com.fleexspace.masterdata.domain.Customer.Status status);
}
