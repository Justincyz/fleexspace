package com.fleexspace.billing;

import com.fleexspace.billing.service.BalanceWarningService;
import com.fleexspace.billing.service.CustomerCreditService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerCreditLimitRepository;
import com.fleexspace.outbound.service.OrderableAmountService;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.WarningEventService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-07 授信按币种与余额预警：TC-WP01-013（授信按订单币种，本包转全覆盖）/
 * TC-WP07-023（预警逐币种判定 + 预警事件必须落 OMP 预警消息）/ TC-WP07-024（到期逐行清零 + 操作日志）。
 * 口径依据：决策 D0006 ②、补丁单 P0004（规格 §4.1 并入待用户批准，实现先行对齐）。
 */
class CreditAndWarningTest extends AbstractBillingTest {

    @Autowired
    private CustomerCreditService creditService;
    @Autowired
    private OrderableAmountService orderableAmountService;
    @Autowired
    private BalanceWarningService warningService;
    @Autowired
    private WarningEventService warningEventService;
    @Autowired
    private CustomerCreditLimitRepository creditLimitRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;

    @Test
    void tcWp01_013_creditIsPerCurrency_orderableUsesOrderCurrency() {
        Customer c = newCustomer();
        c.getBalances().put("EUR", bd("10"));
        c.getBalances().put("USD", bd("5"));
        c = customerRepository.save(c);
        creditService.setCreditLimit(TENANT, c.getId(), "EUR", bd("100"), null, OPERATOR);

        LocalDate today = LocalDate.now();
        // EUR 单：余额 10 + EUR 授信 100 = 110
        assertEquals(0, bd("110").compareTo(orderableAmountService.orderableAmount(c, "EUR", today)));
        // USD 单：无 USD 授信行 → 授信按 0，可下单 = 余额 5（不得借用 EUR 授信）
        assertEquals(0, bd("5").compareTo(orderableAmountService.orderableAmount(c, "USD", today)));
        assertEquals(0, orderableAmountService.creditFor(c, "USD", today).signum());
        // 任意第三币种：余额与授信均为 0
        assertEquals(0, orderableAmountService.orderableAmount(c, "GBP", today).signum());
    }

    @Test
    void tc023_balanceWarningPerCurrency_andEventLandsInOmpWarningList() {
        Customer c = newCustomer();
        c.getBalances().put("USD", bd("163.2"));
        c.setWarningBalance(bd("250"));
        c = customerRepository.save(c);
        creditService.setCreditLimit(TENANT, c.getId(), "USD", bd("41"), null, OPERATOR);
        // 可下单 = 163.2 + 41 = 204.2 < 预警余额 250 → 触发（批次 H/J 实测口径：按可下单金额判定）
        var result = warningService.evaluate(TENANT, c.getId());
        assertEquals(Boolean.TRUE, result.get("USD"));
        assertTrue(warningService.isWarning(TENANT, c.getId(), "USD"));
        // 复刻修正：预警事件必须落 OMP 预警消息记录（领星列表恒 0 条为缺陷）
        var events = warningEventService.listByCustomer(TENANT, c.getId());
        assertTrue(events.stream().anyMatch(e -> "BALANCE".equals(e.getWarningType())
                && e.getMessage().contains("[USD]")));
        // 重复评估不重复落记录
        int countAfterFirst = warningEventService.listByCustomer(TENANT, c.getId()).size();
        warningService.evaluate(TENANT, c.getId());
        assertEquals(countAfterFirst, warningEventService.listByCustomer(TENANT, c.getId()).size());

        // 对照：可下单 204.2 vs 预警 150 → 不触发
        Customer rich = newCustomer();
        rich.getBalances().put("USD", bd("163.2"));
        rich.setWarningBalance(bd("150"));
        rich = customerRepository.save(rich);
        creditService.setCreditLimit(TENANT, rich.getId(), "USD", bd("41"), null, OPERATOR);
        assertEquals(Boolean.FALSE, warningService.evaluate(TENANT, rich.getId()).get("USD"));
    }

    @Test
    void tc024_creditExpiryClearsPerCurrencyLine_withAuditLog() {
        Customer c = newCustomer();
        c.getBalances().put("USD", bd("-20"));
        c = customerRepository.save(c);
        LocalDate yesterday = LocalDate.now().minusDays(1);
        creditService.setCreditLimit(TENANT, c.getId(), "USD", bd("100"), yesterday, OPERATOR);
        creditService.setCreditLimit(TENANT, c.getId(), "EUR", bd("50"), null, OPERATOR);

        int cleared = creditService.expireCreditLimits(TENANT, LocalDate.now(), OPERATOR);
        assertTrue(cleared >= 1);
        var lines = creditLimitRepository.findByTenantIdAndCustomerId(TENANT, c.getId());
        var usd = lines.stream().filter(l -> "USD".equals(l.getCurrency())).findFirst().orElseThrow();
        var eur = lines.stream().filter(l -> "EUR".equals(l.getCurrency())).findFirst().orElseThrow();
        // 到期行：额度清零 + 到期日清空；未到期行不受影响（逐行执行）
        assertEquals(0, usd.getLimitAmount().signum());
        assertEquals(null, usd.getExpiryDate());
        assertEquals(0, bd("50").compareTo(eur.getLimitAmount()));
        // 已使用额度（余额）不变
        Customer reloaded = customerRepository.findByTenantIdAndId(TENANT, c.getId()).orElseThrow();
        assertEquals(0, bd("-20").compareTo(reloaded.getBalances().get("USD")));
        // 清零落操作日志（TC-WP01-015 留痕口径）
        Long customerId = c.getId();
        assertTrue(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(TENANT, "CREDIT_EXPIRED_CLEARED")
                .stream().anyMatch(a -> String.valueOf(customerId).equals(a.getTargetId())));
    }
}
