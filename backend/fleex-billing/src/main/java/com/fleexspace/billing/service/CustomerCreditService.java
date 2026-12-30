package com.fleexspace.billing.service;

import com.fleexspace.common.jpa.AdvisoryLock;
import org.springframework.beans.factory.annotation.Autowired;

import com.fleexspace.common.domain.CurrencyCodes;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.CustomerCreditLimit;
import com.fleexspace.masterdata.repo.CustomerCreditLimitRepository;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 客户授信维护（规格 §4.1 补丁 P0004 / 决策 D0006 ②）：授信按「客户 × 币种」逐行建模——
 * 设定（每币种一行：额度 + 到期日）、查询（矩阵形态）、到期清零（逐行执行、互不影响）。
 * 到期清零口径（规格 §5.7 + TC-WP07-024 实测）：到期日当天 24 点清零——到期日 < 今日的行，
 * limit 清零并清空到期日，已使用额度（余额）不变，清零动作落操作日志（TC-WP01-015：授信清零须留痕）。
 */
@Service
public class CustomerCreditService {

    @Autowired AdvisoryLock advisoryLock;

    private final CustomerCreditLimitRepository creditLimitRepository;
    private final CustomerRepository customerRepository;
    private final AuditService auditService;

    public CustomerCreditService(CustomerCreditLimitRepository creditLimitRepository,
                                 CustomerRepository customerRepository,
                                 AuditService auditService) {
        this.creditLimitRepository = creditLimitRepository;
        this.customerRepository = customerRepository;
        this.auditService = auditService;
    }

    /** 设定某币种授信行（新增或覆盖该币种行；其他币种行不受影响）。 */
    @Transactional
    public CustomerCreditLimit setCreditLimit(Long tenantId, Long customerId, String currency,
                                              BigDecimal limit, LocalDate expiryDate, String operator) {
        currency = CurrencyCodes.normalize(currency);
        customerRepository.findByTenantIdAndId(tenantId, customerId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId));
        advisoryLock.lock("credit-limit:" + tenantId + ":" + customerId + ":" + currency); // 深挖五十五
        CustomerCreditLimit line = creditLimitRepository
                .findByTenantIdAndCustomerIdAndCurrency(tenantId, customerId, currency)
                .orElseGet(CustomerCreditLimit::new);
        line.setTenantId(tenantId);
        line.setCustomerId(customerId);
        line.setCurrency(currency);
        line.setLimitAmount(limit == null ? BigDecimal.ZERO : limit);
        line.setExpiryDate(expiryDate);
        line.setCreatedBy(operator);
        line.setUpdatedBy(operator);
        CustomerCreditLimit saved = creditLimitRepository.save(line);
        auditService.record(tenantId, "USER", operator, "CREDIT_LIMIT_SET", "Customer",
                String.valueOf(customerId),
                "授信设定：" + currency + " 额度 " + saved.getLimitAmount().stripTrailingZeros().toPlainString()
                        + (expiryDate == null ? "（无到期日）" : "，到期日 " + expiryDate));
        return saved;
    }

    /** 客户授信矩阵（按币种逐行）。 */
    @Transactional(readOnly = true)
    public List<CustomerCreditLimit> listCreditLimits(Long tenantId, Long customerId) {
        return creditLimitRepository.findByTenantIdAndCustomerId(tenantId, customerId);
    }

    /**
     * 到期清零（定时任务入口）：逐币种行执行——到期行 limit → 0 并清空到期日，其余行不动；
     * 一期遗留标量授信（客户无任何授信行时）同口径一并清零。每次清零落操作日志。返回清零行数。
     */
    @Transactional
    public int expireCreditLimits(Long tenantId, LocalDate today, String operator) {
        int cleared = 0;
        for (CustomerCreditLimit candidate : creditLimitRepository.findByTenantId(tenantId)) {
            if (candidate.getExpiryDate() == null || !candidate.expiredAsOf(today)) {
                continue;
            }
            // 深挖十四轮：到期候选行锁复检——调度双跑/与手动改授信并发只清零计数一次
            CustomerCreditLimit line = creditLimitRepository
                    .findByTenantIdAndIdLocked(tenantId, candidate.getId()).orElse(candidate);
            if (line.getExpiryDate() != null && line.expiredAsOf(today)
                    && line.getLimitAmount() != null && line.getLimitAmount().signum() != 0) {
                BigDecimal old = line.getLimitAmount();
                line.setLimitAmount(BigDecimal.ZERO);
                line.setExpiryDate(null);
                line.setUpdatedBy(operator);
                creditLimitRepository.save(line);
                auditService.record(tenantId, "SYSTEM", operator, "CREDIT_EXPIRED_CLEARED", "Customer",
                        String.valueOf(line.getCustomerId()),
                        "授信到期清零：" + line.getCurrency() + " 额度 " + old.stripTrailingZeros().toPlainString()
                                + " → 0，到期日清空（逐币种行执行，其他币种不受影响）");
                cleared++;
            } else if (line.getExpiryDate() != null && line.expiredAsOf(today)) {
                // 额度已为 0 的到期行也清到期日，保持「到期自动清零并清到期日」的完整口径
                line.setExpiryDate(null);
                line.setUpdatedBy(operator);
                creditLimitRepository.save(line);
            }
        }
        // 遗留标量兼容：无任何授信行的客户，标量授信到期同口径清零
        for (Customer candidate : customerRepository.findByTenantId(tenantId)) {
            if (candidate.getCreditExpiry() == null || !candidate.getCreditExpiry().isBefore(today)) {
                continue;
            }
            // 深挖十四轮：到期候选客户行锁复检（与余额过账同锁），双跑只清零计数一次
            Customer customer = customerRepository
                    .findByTenantIdAndIdForUpdate(tenantId, candidate.getId()).orElse(candidate);
            if (customer.getCreditExpiry() != null && customer.getCreditExpiry().isBefore(today)
                    && customer.getCreditLimit() != null && customer.getCreditLimit().signum() != 0
                    && creditLimitRepository.findByTenantIdAndCustomerId(tenantId, customer.getId()).isEmpty()) {
                BigDecimal old = customer.getCreditLimit();
                customer.setCreditLimit(BigDecimal.ZERO);
                customer.setCreditExpiry(null);
                customer.setUpdatedBy(operator);
                customerRepository.save(customer);
                auditService.record(tenantId, "SYSTEM", operator, "CREDIT_EXPIRED_CLEARED", "Customer",
                        String.valueOf(customer.getId()),
                        "授信到期清零（遗留标量）：" + old.stripTrailingZeros().toPlainString() + " → 0，到期日清空");
                cleared++;
            }
        }
        return cleared;
    }
}
