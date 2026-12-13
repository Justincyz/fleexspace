package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.CustomerCreditLimit;
import com.fleexspace.masterdata.repo.CustomerCreditLimitRepository;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * D-50-01 后端腿（TC-WP07-023 OMS 读面）：GET /api/oms/billing/balance-warning
 * 账号定界逐币种回 {currency, balance, creditLimit, orderableAmount, warningBalance}；
 * 未配置阈值回 null（不预警）；子账号同客户口径；跨客户隔离（不接受自报 customerId）。
 * 顺带钉 /api/oms/report/stock 库存汇总数据面（OMS 口径：在库含锁定 + 在途）。
 */
@AutoConfigureMockMvc
class OmsBalanceWarningEndpointsTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired CustomerRepository customerRepository;
    @Autowired CustomerCreditLimitRepository creditLimitRepository;
    @Autowired OmsAccountService accountService;
    @Autowired OmsRoleService roleService;
    @Autowired InventoryRepository inventoryRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired InboundLineRepository inboundLineRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private Customer newCustomer(Long tid, String admin, Map<String, BigDecimal> balances,
                                 BigDecimal warningBalance) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "预警客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800008888", true, Set.of(),
                "cust@example.com", "13800008888"), "op");
        c.setBalances(new java.util.HashMap<>(balances));
        c.setWarningBalance(warningBalance);
        return customerRepository.save(c);
    }

    private void credit(Long tid, Long customerId, String currency, String limit, LocalDate expiry) {
        CustomerCreditLimit line = new CustomerCreditLimit();
        line.setTenantId(tid);
        line.setCustomerId(customerId);
        line.setCurrency(currency);
        line.setLimitAmount(new BigDecimal(limit));
        line.setExpiryDate(expiry);
        creditLimitRepository.save(line);
    }

    private JsonNode balanceWarning(Long tid, String account) throws Exception {
        String body = mockMvc.perform(get("/api/oms/billing/balance-warning")
                        .header("X-Tenant-Id", tid).param("account", account))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return MAPPER.readTree(body).path("data");
    }

    private static void assertAmount(String expected, JsonNode node) {
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()),
                "期望 " + expected + " 实际 " + node);
    }

    @Test
    void balanceWarning_perCurrency_orderableAndThreshold() throws Exception {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-BW-" + n, "预警租户" + n, "5PAE");
        Long tid = t.getId();
        String admin = "bw-admin-" + n;
        Customer c = newCustomer(tid, admin,
                Map.of("USD", new BigDecimal("100"), "EUR", new BigDecimal("50")),
                new BigDecimal("200"));
        credit(tid, c.getId(), "USD", "30", null);
        credit(tid, c.getId(), "EUR", "999", LocalDate.now().minusDays(1)); // 已到期 → 按 0
        credit(tid, c.getId(), "GBP", "10", null); // 仅授信无余额币种亦入列

        JsonNode data = balanceWarning(tid, admin);
        assertEquals(3, data.size());
        // 币种升序：EUR / GBP / USD
        assertEquals("EUR", data.get(0).path("currency").asText());
        assertAmount("50", data.get(0).path("balance"));
        assertAmount("0", data.get(0).path("creditLimit"));
        assertAmount("50", data.get(0).path("orderableAmount"));
        assertAmount("200", data.get(0).path("warningBalance"));
        assertEquals("GBP", data.get(1).path("currency").asText());
        assertAmount("0", data.get(1).path("balance"));
        assertAmount("10", data.get(1).path("creditLimit"));
        assertAmount("10", data.get(1).path("orderableAmount"));
        assertEquals("USD", data.get(2).path("currency").asText());
        assertAmount("100", data.get(2).path("balance"));
        assertAmount("30", data.get(2).path("creditLimit"));
        assertAmount("130", data.get(2).path("orderableAmount"));
        assertAmount("200", data.get(2).path("warningBalance"));
    }

    @Test
    void balanceWarning_unsetThreshold_nullAndSubAccountSameCustomer() throws Exception {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-BW2-" + n, "预警租户" + n, "5PAE");
        Long tid = t.getId();
        String admin = "bw2-admin-" + n;
        Customer c = newCustomer(tid, admin, Map.of("USD", new BigDecimal("-5")), null);
        String sub = "bw2-sub-" + n;
        var role = roleService.createRole(tid, c.getId(), "预警子账号角色" + n,
                Set.of("oms:unrelated"), "op");
        accountService.createSubAccount(tid, c.getId(), sub, "Sub#1234x",
                role.getId(), sub + "@example.com", null, true, Set.of());

        JsonNode data = balanceWarning(tid, sub);
        assertEquals(1, data.size());
        assertAmount("-5", data.get(0).path("orderableAmount"));
        assertTrue(data.get(0).path("warningBalance").isNull(), "未配置阈值应回 null（不预警）");
    }

    @Test
    void balanceWarning_crossCustomerIsolation_andUnknownAccount404() throws Exception {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-BW3-" + n, "预警租户" + n, "5PAE");
        Long tid = t.getId();
        String adminA = "bw3-a-" + n;
        String adminB = "bw3-b-" + n;
        newCustomer(tid, adminA, Map.of("USD", new BigDecimal("111")), new BigDecimal("200"));
        newCustomer(tid, adminB, Map.of("USD", new BigDecimal("777")), new BigDecimal("1"));

        JsonNode a = balanceWarning(tid, adminA);
        assertEquals(1, a.size());
        assertAmount("111", a.get(0).path("balance"));
        JsonNode b = balanceWarning(tid, adminB);
        assertAmount("777", b.get(0).path("balance"));

        mockMvc.perform(get("/api/oms/billing/balance-warning")
                        .header("X-Tenant-Id", tid).param("account", "bw3-ghost-" + n))
                .andExpect(status().isNotFound());
    }

    @Test
    void reportStock_returnsOmsCaliberTotals() throws Exception {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-BW4-" + n, "库存租户" + n, "5PAE");
        Long tid = t.getId();
        String admin = "bw4-admin-" + n;
        Customer c = newCustomer(tid, admin, Map.of(), null);
        Customer other = newCustomer(tid, "bw4-other-" + n, Map.of(), null);

        Inventory row = new Inventory();
        row.setTenantId(tid);
        row.setCustomerId(c.getId());
        row.setWarehouseId(91001L);
        row.setProductId(92001L);
        row.setLocationId(93001L);
        row.setBatchNo(LocalDate.now());
        row.setQtyTotal(10);
        row.setQtyAvailable(7);
        row.setQtyLocked(3);
        // D-53-01：账本 qty_in_transit 无生产写入方、不得再作在途真源——
        // 置诱饵值 77，在途期望 4 只能来自下方审核通过的入库预报单据口径
        row.setQtyInTransit(77);
        inventoryRepository.save(row);

        InboundOrder inbound = new InboundOrder();
        inbound.setTenantId(tid);
        inbound.setDocNo("BW4-IT-" + n);
        inbound.setCustomerId(c.getId());
        inbound.setWarehouseId(91001L);
        inbound.setArrivalType(InboundOrder.ArrivalType.EXPRESS_PARCEL);
        inbound.setStatus(InboundOrder.Status.SUBMITTED);
        inbound = inboundOrderRepository.save(inbound);
        InboundLine inboundLine = new InboundLine();
        inboundLine.setTenantId(tid);
        inboundLine.setInboundOrderId(inbound.getId());
        inboundLine.setProductId(92001L);
        inboundLine.setForecastQty(4);
        inboundLine.setReceivedQty(0);
        inboundLine.setPutawayQty(0);
        inboundLineRepository.save(inboundLine);

        Inventory otherRow = new Inventory();
        otherRow.setTenantId(tid);
        otherRow.setCustomerId(other.getId());
        otherRow.setWarehouseId(91001L);
        otherRow.setProductId(92001L);
        otherRow.setLocationId(93002L);
        otherRow.setBatchNo(LocalDate.now());
        otherRow.setQtyTotal(99);
        otherRow.setQtyAvailable(99);
        otherRow.setQtyInTransit(99);
        inventoryRepository.save(otherRow);

        mockMvc.perform(get("/api/oms/report/stock")
                        .header("X-Tenant-Id", tid).param("account", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.report").value("stock"))
                .andExpect(jsonPath("$.data.stockInWarehouse").value(10))
                .andExpect(jsonPath("$.data.stockInTransit").value(4))
                .andExpect(jsonPath("$.data.stockTotalOmsCaliber").value(14));
    }
}
