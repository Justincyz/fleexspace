package com.fleexspace.billing.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerCreditLimitRepository;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.outbound.service.OrderableAmountService;
import com.fleexspace.platform.domain.WarningEvent;
import com.fleexspace.platform.service.WarningEventService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 余额预警（规格 §5.7 / TC-WP07-023，P0004 衔接口径）：逐币种判定——
 * 任一币种的可下单金额（该币种余额 + 该币种授信）< 客户预警余额（标量阈值、同币种数值比较）即触发该币种预警。
 * 复刻修正：预警事件必须落 OMP 预警消息记录（领星原行为为列表恒 0 条、且预警设置带套餐锁——缺陷）；
 * 同一客户同币种已有未处理预警时不重复落记录（防刷屏），恢复后（可下单金额回到阈值上）不再触发。
 */
@Service
public class BalanceWarningService {

    public static final String WARNING_TYPE = "BALANCE";

    private final CustomerRepository customerRepository;
    private final CustomerCreditLimitRepository creditLimitRepository;
    private final OrderableAmountService orderableAmountService;
    private final WarningEventService warningEventService;

    public BalanceWarningService(CustomerRepository customerRepository,
                                 CustomerCreditLimitRepository creditLimitRepository,
                                 OrderableAmountService orderableAmountService,
                                 WarningEventService warningEventService) {
        this.customerRepository = customerRepository;
        this.creditLimitRepository = creditLimitRepository;
        this.orderableAmountService = orderableAmountService;
        this.warningEventService = warningEventService;
    }

    /** 某币种当前是否触发预警（只读口径，OMS 实时比对同源）。 */
    @Transactional(readOnly = true)
    public boolean isWarning(Long tenantId, Long customerId, String currency) {
        Customer customer = load(tenantId, customerId);
        if (customer.getWarningBalance() == null) {
            return false;
        }
        BigDecimal orderable = orderableAmountService.orderableAmount(customer, currency, LocalDate.now());
        return orderable.compareTo(customer.getWarningBalance()) < 0;
    }

    /**
     * 逐币种评估并落记录：返回 币种 → 是否触发。
     * 评估币种集合 = 客户余额币种 ∪ 授信行币种（P0004：预警按币种各算各的）。
     */
    @Transactional
    public Map<String, Boolean> evaluate(Long tenantId, Long customerId) {
        Customer customer = load(tenantId, customerId);
        Map<String, Boolean> result = new LinkedHashMap<>();
        if (customer.getWarningBalance() == null) {
            return result;
        }
        Set<String> currencies = new LinkedHashSet<>();
        if (customer.getBalances() != null) {
            currencies.addAll(customer.getBalances().keySet());
        }
        creditLimitRepository.findByTenantIdAndCustomerId(tenantId, customerId)
                .forEach(line -> currencies.add(line.getCurrency()));
        for (String currency : currencies) {
            BigDecimal orderable = orderableAmountService.orderableAmount(customer, currency, LocalDate.now());
            boolean triggered = orderable.compareTo(customer.getWarningBalance()) < 0;
            result.put(currency, triggered);
            if (triggered && !hasOpenWarning(tenantId, customerId, currency)) {
                warningEventService.record(tenantId, WARNING_TYPE, customerId,
                        "[" + currency + "] 余额预警：可下单金额 " + orderable.stripTrailingZeros().toPlainString()
                                + " 低于预警余额 " + customer.getWarningBalance().stripTrailingZeros().toPlainString()
                                + "（口径：该币种余额 + 该币种授信 < 预警余额）");
            }
        }
        return result;
    }

    private boolean hasOpenWarning(Long tenantId, Long customerId, String currency) {
        for (WarningEvent event : warningEventService.listByCustomer(tenantId, customerId)) {
            if (!event.isHandled() && WARNING_TYPE.equals(event.getWarningType())
                    && event.getMessage() != null && event.getMessage().startsWith("[" + currency + "]")) {
                return true;
            }
        }
        return false;
    }

    private Customer load(Long tenantId, Long customerId) {
        return customerRepository.findByTenantIdAndId(tenantId, customerId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId));
    }
}
