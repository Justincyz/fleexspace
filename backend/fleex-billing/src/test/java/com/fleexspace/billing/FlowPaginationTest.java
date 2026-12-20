package com.fleexspace.billing;

import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.service.BalanceLedgerService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 资金流水分页（backend/README §120）：size 1~200 钳制、total 全量、币种筛选同源。 */
class FlowPaginationTest extends AbstractBillingTest {

    @Autowired BalanceLedgerService ledger;
    @Autowired CustomerRepository customers;

    @Test
    void pageFlowsClampsAndCounts() {
        Customer c = new Customer();
        c.setTenantId(TENANT);
        c.setCode("MUSETEST-FLOWPAGE");
        c.setName("分页测试客户"); c.setAdminAccount("flowpage"); c.setStatus(Customer.Status.ACTIVE);
        c = customers.save(c);
        for (int i = 0; i < 5; i++) {
            ledger.post(TENANT, c.getId(), "USD", BalanceFlow.Type.RECHARGE_CREDIT,
                    new BigDecimal("1.0000"), "TEST", null, "FLOWPAGE-" + i, "分页造景", OPERATOR);
        }
        var p0 = ledger.pageFlows(TENANT, c.getId(), null, 0, 2);
        assertEquals(5, p0.total());
        assertEquals(2, p0.items().size());
        assertEquals(1, ledger.pageFlows(TENANT, c.getId(), null, 2, 2).items().size());
        assertEquals(200, ledger.pageFlows(TENANT, c.getId(), null, 0, 999).size());
        assertEquals(1, ledger.pageFlows(TENANT, c.getId(), null, -1, 0).size());
        assertEquals(0, ledger.pageFlows(TENANT, c.getId(), "EUR", 0, 50).total());
    }
}
