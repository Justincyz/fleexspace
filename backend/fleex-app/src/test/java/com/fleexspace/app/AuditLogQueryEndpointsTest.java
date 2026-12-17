package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.outbound.service.WarehouseRoutingService;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 操作审计日志查询面：分类筛选、批量/配置/连接覆盖、敏感字段脱敏。 */
@AutoConfigureMockMvc
class AuditLogQueryEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired WarehouseRoutingService routingService;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired AuditService auditService;

    @Test
    void auditQuery_coversBatchConfigConnectionAndRedactsSensitiveDetail() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-AUDIT-" + n, "审计租户" + n, "5PAE").getId();
        Customer customer = new Customer();
        customer.setTenantId(tid);
        customer.setCode("5PAE8" + String.format("%02d", n));
        customer.setName("审计客户" + n);
        customer.setAdminAccount("auditcust" + n);
        customer.setStatus(Customer.Status.ACTIVE);
        customer = customerRepository.save(customer);
        Warehouse warehouse = new Warehouse();
        warehouse.setTenantId(tid);
        warehouse.setCode("AWH" + n);
        warehouse.setName("审计仓" + n);
        warehouse.setCurrency("USD");
        warehouse.setTimezone("America/Los_Angeles");
        warehouse.setEnabled(true);
        warehouse = warehouseRepository.save(warehouse);

        routingService.saveConfig(tid, customer.getId(),
                new WarehouseRoutingService.ConfigCommand(true, "USPS", List.of(warehouse.getId())),
                "audit-op");
        IntegrationConnection connection = connectionService.create(tid,
                new IntegrationConnectionService.CreateConnectionCommand(customer.getId(),
                        "ERP-AUDIT-" + n, IntegrationCanonical.Environment.PRODUCTION,
                        List.of(warehouse.getId()), false, null, null), "audit-op");
        connectionService.updateSettings(tid, connection.getId(), true,
                "https://example.com/callback?token=do-not-store", List.of(warehouse.getId()),
                "audit-op");

        mockMvc.perform(post("/api/omp/integration/exceptions/batch-resolve")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[999999],\"resolution\":\"checked\"}"))
                .andExpect(status().isOk());

        auditService.record(tid, "EMPLOYEE", "audit-op", "PLATFORM_CUSTOM_TOKEN_CONNECTED",
                "PlatformConnection", "42",
                "token=raw-token password: raw-password {\"secret\":\"raw-secret\","
                        + "\"apiKey\":\"raw-key\"} Authorization: Bearer raw-bearer");

        JsonNode batch = query(tid, "BATCH", null);
        assertEquals(1, batch.path("total").asLong());
        assertEquals("BATCH_EXCEPTION_RESOLVE", batch.path("items").get(0).path("action").asText());
        assertTrue(batch.path("items").get(0).path("detail").asText().contains("failed=1"));

        JsonNode config = query(tid, "CONFIGURATION", "WAREHOUSE_ROUTING");
        assertEquals(1, config.path("total").asLong());
        assertEquals("WAREHOUSE_ROUTING_CONFIG_UPDATED",
                config.path("items").get(0).path("action").asText());

        JsonNode conn = query(tid, "CONNECTION", "INTEGRATION_CONNECTION_SETTINGS_UPDATED");
        assertEquals(1, conn.path("total").asLong());
        assertFalse(conn.toString().contains("do-not-store"));

        JsonNode sensitive = query(tid, "CONNECTION", "PLATFORM_CUSTOM_TOKEN_CONNECTED");
        String detail = sensitive.path("items").get(0).path("detail").asText();
        assertFalse(detail.contains("raw-token"));
        assertFalse(detail.contains("raw-password"));
        assertFalse(detail.contains("raw-secret"));
        assertFalse(detail.contains("raw-key"));
        assertFalse(detail.contains("raw-bearer"));
        assertTrue(detail.contains("[REDACTED]"));
    }

    private JsonNode query(long tid, String category, String keyword) throws Exception {
        var req = get("/api/omp/audit-logs").header("X-Tenant-Id", tid)
                .param("category", category).param("actorType", "EMPLOYEE");
        if (keyword != null) {
            req.param("keyword", keyword);
        }
        String resp = mockMvc.perform(req).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }
}
