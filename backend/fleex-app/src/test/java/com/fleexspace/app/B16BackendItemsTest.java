package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.VerificationCodeSender;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B16 后端小项（D0019 B16①②）：① /me 仓库装配逐仓下发币种（与时区同批、三端同源）；
 * ② 首页汇总数据面挂既有首页权限节点（OMP-15 / WMS-13，不新造节点）——
 * 无节点员工直链 summary/range/dashboard values 回 403，持子节点（数据看板查看）放行。
 * OMS 权限树无首页节点（菜单 oms.home 无目录码），不新造节点，维持账号定界口径。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.security.legacy-header-mode=false")
class B16BackendItemsTest extends AbstractIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String EMP_PW = "Emp!234567";
    private static final String CUST_PW = "Cust!234567";
    static final AtomicReference<String> LAST_CODE = new AtomicReference<>();

    @TestConfiguration
    static class CapturingSenderConfig {
        @Bean
        @Primary
        VerificationCodeSender capturingVerificationCodeSender() {
            return (channel, target, plainCode) -> LAST_CODE.set(plainCode);
        }
    }

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired EmployeeService employeeService;
    @Autowired CustomerService customerService;
    @Autowired WarehouseRepository warehouseRepository;

    private record Fx(long tenantId, Warehouse usd, Warehouse eur, Customer customer) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-B16-" + n, "B16租户" + n, "5PAE").getId();
        Warehouse usd = saveWarehouse(tid, "B16USD-" + n, "USD", "America/Los_Angeles");
        Warehouse eur = saveWarehouse(tid, "B16EUR-" + n, "EUR", "Europe/Berlin");
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "B16客户" + n, "Co.", "US", "b16cust-" + n, CUST_PW,
                "b16cust-" + n + "@example.com", "18900002222", true,
                Set.of(usd.getId(), eur.getId()), "b16cust-" + n + "@example.com", "18900002222"), "b16-op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "b16-op");
        return new Fx(tid, usd, eur, customerService.getCustomer(tid, c.getId()));
    }

    private Warehouse saveWarehouse(long tid, String code, String currency, String timezone) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code + "仓");
        w.setCurrency(currency);
        w.setTimezone(timezone);
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private Employee employee(long tid, String account, Set<String> ompPerms, Set<String> wmsPerms) {
        PlatformRole role = employeeService.createRole(tid, "B16角色-" + account, ompPerms, wmsPerms);
        return employeeService.createEmployee(tid, account, "员工" + account, EMP_PW, role.getId());
    }

    private String login(String path, long tenantId, String account, String password) throws Exception {
        boolean oms = path.startsWith("/api/oms/");
        String body = oms
                ? "{\"account\":\"" + account + "\",\"password\":\"" + password
                        + "\",\"deviceId\":\"b16-device\"}"
                : "{\"account\":\"" + account + "\",\"password\":\"" + password + "\"}";
        String resp = mockMvc.perform(post(path)
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode data = MAPPER.readTree(resp).path("data");
        if (data.hasNonNull("token")) {
            return data.path("token").asText();
        }
        String verifyResp = mockMvc.perform(post("/api/oms/auth/login/verify")
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":" + data.path("challengeId").asLong()
                                + ",\"code\":\"" + LAST_CODE.get() + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(verifyResp).path("data").path("token").asText();
    }

    private JsonNode meWarehouses(String path, String token) throws Exception {
        String resp = mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data").path("warehouses");
    }

    /** B16①：三端 /me 逐仓 currency 与仓库实体原值一致（USD/EUR 不串仓）。 */
    @Test
    void me_warehousesCarryCurrencyOnAllEnds() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee emp = employee(fx.tenantId(), "b16me" + n, Set.of("B16-O"), Set.of("B16-W"));
        String empToken = login("/api/omp/auth/login", fx.tenantId(), emp.getAccount(), EMP_PW);

        for (String path : new String[]{"/api/omp/auth/me", "/api/wms/auth/me"}) {
            JsonNode warehouses = meWarehouses(path, empToken);
            assertThat(warehouses.size()).isEqualTo(2);
            assertThat(warehouses.get(0).path("code").asText()).isEqualTo(fx.usd().getCode());
            assertThat(warehouses.get(0).path("currency").asText()).isEqualTo("USD");
            assertThat(warehouses.get(1).path("code").asText()).isEqualTo(fx.eur().getCode());
            assertThat(warehouses.get(1).path("currency").asText()).isEqualTo("EUR");
        }

        String omsToken = login("/api/oms/auth/login", fx.tenantId(),
                fx.customer().getAdminAccount(), CUST_PW);
        JsonNode omsWarehouses = meWarehouses("/api/oms/auth/me", omsToken);
        assertThat(omsWarehouses.size()).isEqualTo(2);
        assertThat(omsWarehouses.get(0).path("currency").asText()).isEqualTo("USD");
        assertThat(omsWarehouses.get(1).path("currency").asText()).isEqualTo("EUR");
    }

    /** B16②：无首页节点员工直链 OMP 首页数据面 403；持 OMP-15.1.1（数据看板查看）放行。 */
    @Test
    void ompHomeData_requiresHomeNode() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        Employee noHome = employee(fx.tenantId(), "b16no" + n, Set.of("OMP-1.1.2"), Set.of("WMS-1"));
        String noToken = login("/api/omp/auth/login", fx.tenantId(), noHome.getAccount(), EMP_PW);
        for (String path : new String[]{"/api/omp/home/summary", "/api/omp/home/range",
                "/api/omp/dashboard/values"}) {
            mockMvc.perform(get(path).header("Authorization", "Bearer " + noToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }

        Employee withHome = employee(fx.tenantId(), "b16yes" + n, Set.of("OMP-15.1.1"), Set.of("WMS-13.1.1"));
        String yesToken = login("/api/omp/auth/login", fx.tenantId(), withHome.getAccount(), EMP_PW);
        for (String path : new String[]{"/api/omp/home/summary", "/api/omp/home/range",
                "/api/omp/dashboard/values"}) {
            mockMvc.perform(get(path).header("Authorization", "Bearer " + yesToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value("0"));
        }
    }

    /** B16②：WMS 首页数据面挂 WMS-13——无节点 403、持 WMS-13.1.1 放行，两端权限集不串。 */
    @Test
    void wmsHomeData_requiresHomeNode() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        // OMP 有首页节点、WMS 没有：WMS 面仍须拦截（按端取权限集）
        Employee ompOnly = employee(fx.tenantId(), "b16wno" + n, Set.of("OMP-15"), Set.of("WMS-1"));
        String noToken = login("/api/wms/auth/login", fx.tenantId(), ompOnly.getAccount(), EMP_PW);
        for (String path : new String[]{"/api/wms/home/summary", "/api/wms/home/range",
                "/api/wms/dashboard/values"}) {
            mockMvc.perform(get(path).param("warehouseId", String.valueOf(fx.usd().getId()))
                            .header("Authorization", "Bearer " + noToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }

        Employee withHome = employee(fx.tenantId(), "b16wyes" + n, Set.of("OMP-1"), Set.of("WMS-13.1.1"));
        String yesToken = login("/api/wms/auth/login", fx.tenantId(), withHome.getAccount(), EMP_PW);
        for (String path : new String[]{"/api/wms/home/summary", "/api/wms/home/range",
                "/api/wms/dashboard/values"}) {
            mockMvc.perform(get(path).param("warehouseId", String.valueOf(fx.usd().getId()))
                            .header("Authorization", "Bearer " + yesToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value("0"));
        }
    }
}
