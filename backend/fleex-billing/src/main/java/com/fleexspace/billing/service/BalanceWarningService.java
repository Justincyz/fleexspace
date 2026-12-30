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
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 余额预警（规格 §5.7 / TC-WP07-023，P0004 衔接口径）：逐币种判定——
 * 任一币种的可下单金额（该币种余额 + 该币种授信）< 客户预警余额（标量阈值、同币种数值比较）即触发该币种预警。
 * 复刻修正：预警事件必须落 OMP 预警消息记录（领星原行为为列表恒 0 条、且预警设置带套餐锁——缺陷）；
 * 同一客户同币种已有未处理预警时不重复落记录（防刷屏），恢复后（可下单金额回到阈值上）不再触发。
 */
@Service
public class BalanceWarningService {

    public static final String WARNING_TYPE = "BALANCE";

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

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
            // 深挖五十轮（§149 预警去重销项）：去重先查后插无锁，并发评估
            // 同客户同币种双落未处理预警事件防刷屏口径被竞态打破。
            // advisory 事务锁按租户+客户+币种串行化复查（同公告确认手法）。
            if (triggered) {
                entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:k, 0))")
                        .setParameter("k", "balance-warn:" + tenantId + ":" + customerId + ":" + currency)
                        .getSingleResult();
            }
            if (triggered && !hasOpenWarning(tenantId, customerId, currency)) {
                warningEventService.record(tenantId, WARNING_TYPE, customerId,
                        "[" + currency + "] 余额预警：可下单金额 " + orderable.stripTrailingZeros().toPlainString()
                                + " 低于预警余额 " + customer.getWarningBalance().stripTrailingZeros().toPlainString()
                                + "（口径：该币种余额 + 该币种授信 < 预警余额）");
            }
        }
        return result;
    }


    /** OMS 余额预警读面行（D-50-01 后端腿）：逐币种余额/有效授信/可下单/预警阈值。 */
    public record BalanceWarningView(String currency, BigDecimal balance, BigDecimal creditLimit,
                                     BigDecimal orderableAmount, BigDecimal warningBalance) {
    }

    /**
     * OMS 账号定界读面数据（只读，不落预警记录）：币种集合与 evaluate 同口径
     * （余额币种 ∪ 授信行币种，P0004 逐币种），币种升序稳定呈现；
     * creditLimit 为有效授信（到期行按 0，与可下单计算同源），故恒有
     * orderableAmount = balance + creditLimit；warningBalance 未配置回 null（不预警）。
     * 无余额且无授信行时回空清单（与 evaluate 空评估同口径，不发明币种）。
     */
    @Transactional(readOnly = true)
    public List<BalanceWarningView> balanceWarningView(Long tenantId, Long customerId) {
        Customer customer = load(tenantId, customerId);
        Set<String> currencies = new TreeSet<>();
        if (customer.getBalances() != null) {
            currencies.addAll(customer.getBalances().keySet());
        }
        creditLimitRepository.findByTenantIdAndCustomerId(tenantId, customerId)
                .forEach(line -> currencies.add(line.getCurrency()));
        LocalDate today = LocalDate.now();
        return currencies.stream().map(currency -> {
            BigDecimal balance = customer.getBalances() == null
                    ? BigDecimal.ZERO
                    : customer.getBalances().getOrDefault(currency, BigDecimal.ZERO);
            BigDecimal credit = orderableAmountService.creditFor(customer, currency, today);
            return new BalanceWarningView(currency, balance, credit,
                    balance.add(credit), customer.getWarningBalance());
        }).toList();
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
