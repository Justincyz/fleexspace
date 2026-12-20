package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.BalanceFlow;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface BalanceFlowRepository extends JpaRepository<BalanceFlow, Long> {

    /** 客户资金流水（OMS 与 OMP 同源同序，TC-WP09-013 逐项一致的唯一数据源）。 */
    List<BalanceFlow> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);

    List<BalanceFlow> findByTenantIdAndCustomerIdAndCurrencyOrderByIdAsc(Long tenantId, Long customerId, String currency);

    Page<BalanceFlow> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId, Pageable pageable);

    Page<BalanceFlow> findByTenantIdAndCustomerIdAndCurrencyOrderByIdAsc(Long tenantId, Long customerId, String currency, Pageable pageable);

    boolean existsByTenantIdAndTypeAndRefDocNo(Long tenantId, BalanceFlow.Type type, String refDocNo);
}
