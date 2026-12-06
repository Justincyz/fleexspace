package com.fleexspace.outbound.service;

import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 可下单金额（规格 §2.3 / §5.7 / §4.1 补丁 P0004）：可下单金额（币种 C）= balance{C} + 授信（币种 C）。
 * 授信按「客户 × 币种」建模（决策 D0006 ②）：有币种 C 的授信行时以行为准（已到期行按 0 计，
 * §5.7 逐行清零口径）；无该币种行时，该币种授信按 0 计——仅当客户完全没有任何授信行时，
 * 回落一期遗留标量 credit_limit（兼容 WP-01/02/05 既有数据，新数据一律走授信行）。
 * 出库提交门槛的唯一数据源（WP-05/WP-06 共用），WP-07 余额预警同源调用。
 */
@Service
public class OrderableAmountService {

    private final CustomerRepository customerRepository;
    private final com.fleexspace.masterdata.repo.CustomerCreditLimitRepository creditLimitRepository;

    public OrderableAmountService(CustomerRepository customerRepository,
                                  com.fleexspace.masterdata.repo.CustomerCreditLimitRepository creditLimitRepository) {
        this.customerRepository = customerRepository;
        this.creditLimitRepository = creditLimitRepository;
    }

    @Transactional(readOnly = true)
    public BigDecimal orderableAmount(Long tenantId, Long customerId, String currency) {
        Customer customer = customerRepository.findByTenantIdAndId(tenantId, customerId)
                .orElseThrow(() -> new IllegalArgumentException("客户不存在: " + customerId));
        return orderableAmount(customer, currency);
    }

    public BigDecimal orderableAmount(Customer customer, String currency) {
        return orderableAmount(customer, currency, LocalDate.now());
    }

    public BigDecimal orderableAmount(Customer customer, String currency, LocalDate asOf) {
        BigDecimal balance = customer.getBalances() == null
                ? BigDecimal.ZERO
                : customer.getBalances().getOrDefault(currency, BigDecimal.ZERO);
        return balance.add(creditFor(customer, currency, asOf));
    }

    /** 某币种可用授信（按 P0004 口径；到期行按 0）。 */
    public BigDecimal creditFor(Customer customer, String currency, LocalDate asOf) {
        var line = creditLimitRepository
                .findByTenantIdAndCustomerIdAndCurrency(customer.getTenantId(), customer.getId(), currency);
        if (line.isPresent()) {
            return line.get().expiredAsOf(asOf) ? BigDecimal.ZERO : line.get().getLimitAmount();
        }
        boolean hasAnyLine = !creditLimitRepository
                .findByTenantIdAndCustomerId(customer.getTenantId(), customer.getId()).isEmpty();
        if (hasAnyLine) {
            return BigDecimal.ZERO;
        }
        // 兼容回落：客户无任何授信行时沿用一期标量字段（到期按 0）
        BigDecimal credit = customer.getCreditLimit() == null ? BigDecimal.ZERO : customer.getCreditLimit();
        if (customer.getCreditExpiry() != null && customer.getCreditExpiry().isBefore(asOf)) {
            credit = BigDecimal.ZERO;
        }
        return credit;
    }
}
