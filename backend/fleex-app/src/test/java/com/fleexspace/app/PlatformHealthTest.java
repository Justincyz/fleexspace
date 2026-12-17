package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.repo.IntegrationExceptionRepository;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.service.PlatformHealthService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 平台连接健康巡检：临期/过期落异常去重、过期置 AUTH_EXPIRED、custom token 不误报。 */
@AutoConfigureMockMvc
class PlatformHealthTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired TenantService tenantService;
    @Autowired PlatformConnectionRepository connectionRepository;
    @Autowired IntegrationExceptionRepository exceptionRepository;
    @Autowired PlatformHealthService healthService;
    @Autowired MockMvc mockMvc;

    private PlatformConnection seed(long tid, String shop, PlatformConnection.AuthMethod method,
                                    Instant tokenExp, Instant refreshExp, boolean hasRefresh) {
        PlatformConnection c = new PlatformConnection();
        c.setTenantId(tid);
        c.setCustomerId(1L);
        c.setPlatformCode("shopify");
        c.setShopCode(shop);
        c.setIntegrationConnectionId(9000L + SEQ.incrementAndGet());
        c.setStatus(PlatformConnection.Status.AUTHORIZED);
        c.setAuthMethod(method);
        c.setAccessTokenCipher("cipher");
        c.setRefreshTokenCipher(hasRefresh ? "cipher" : null);
        c.setTokenExpiresAt(tokenExp);
        c.setRefreshExpiresAt(refreshExp);
        c.setCreatedBy("test");
        c.setUpdatedBy("test");
        return connectionRepository.save(c);
    }

    @Test
    void patrol_expiringAndExpired_raiseOnceAndMark() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-HL-" + n, "健康巡检租户" + n, "5PAE").getId();
        Instant now = Instant.now();
        seed(tid, "healthy.myshopify.com", PlatformConnection.AuthMethod.OAUTH,
                now.plus(Duration.ofDays(30)), now.plus(Duration.ofDays(90)), true);
        seed(tid, "soon.myshopify.com", PlatformConnection.AuthMethod.OAUTH,
                now.plus(Duration.ofDays(30)), now.plus(Duration.ofDays(3)), true);
        var expired = seed(tid, "expired.myshopify.com", PlatformConnection.AuthMethod.OAUTH,
                now.minus(Duration.ofDays(1)), now.minus(Duration.ofHours(1)), true);
        seed(tid, "custom.myshopify.com", PlatformConnection.AuthMethod.CUSTOM_TOKEN,
                null, null, false);

        var first = healthService.patrol(tid, "test-op");
        assertEquals(4, first.scanned());
        assertEquals(1, first.expiringSoon());
        assertEquals(1, first.expired());
        assertEquals(2, first.exceptionsRaised());
        assertEquals(1, first.markedAuthExpired());
        assertEquals(PlatformConnection.Status.AUTH_EXPIRED,
                connectionRepository.findById(expired.getId()).orElseThrow().getStatus());

        var second = healthService.patrol(tid, "test-op");
        assertEquals(0, second.exceptionsRaised(), "同连接同类 OPEN 异常去重不刷屏");
        long open = exceptionRepository
                .findByTenantIdAndStatusOrderByIdDesc(tid, IntegrationExceptionRecord.Status.OPEN)
                .stream().filter(e -> e.getReason().contains("[platform-health:")).count();
        assertEquals(2, open);

        String body = mockMvc.perform(get("/api/omp/integration/platform-connections/health")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        JsonNode data = MAPPER.readTree(body).get("data");
        assertEquals(4, data.size());
        boolean customNoExpiry = false;
        for (JsonNode row : data) {
            if ("custom.myshopify.com".equals(row.get("shopCode").asText())) {
                customNoExpiry = "HEALTHY_NO_EXPIRY".equals(row.get("health").asText());
            }
            assertTrue(!row.toString().contains("cipher"), "令牌永不回显");
        }
        assertTrue(customNoExpiry);

        mockMvc.perform(post("/api/omp/integration/platform-connections/health/patrol")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk());
    }
}
