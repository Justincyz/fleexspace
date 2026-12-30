package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.OmsAccount;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface OmsAccountRepository extends JpaRepository<OmsAccount, Long> {
    Optional<OmsAccount> findByTenantIdAndAccount(Long tenantId, String account);
    /** 深挖四十九轮：账号变更先锁账号行串行化（Locked 命名纳入行锁刷新切面）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from OmsAccount a where a.tenantId = :tenantId and a.account = :account")
    Optional<OmsAccount> findByTenantIdAndAccountLocked(@Param("tenantId") Long tenantId,
                                                        @Param("account") String account);
    boolean existsByTenantIdAndAccount(Long tenantId, String account);
    List<OmsAccount> findByTenantIdAndCustomerId(Long tenantId, Long customerId);
    Optional<OmsAccount> findByTenantIdAndCustomerIdAndType(Long tenantId, Long customerId, OmsAccount.Type type);
}
