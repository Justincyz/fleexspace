package com.fleexspace.app;

import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 安全轮·过渡开关开态（legacy-header-mode=true，来自 fleex-app 测试 application.yml）：
 * 无令牌 + X-Tenant-Id 头按骨架期口径放行（dev/自动化过渡）；但一旦携带令牌，令牌口径优先——
 * 伪造令牌照样 401，不回落到头口径。本类同时是既有 282 例套件在开态下全绿的代表性断言。
 */
@AutoConfigureMockMvc
class TokenAuthLegacyModeTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;

    @Test
    void legacyMode_headerOnlyRequestPasses() throws Exception {
        long tid = tenantService.createTenant("T-LEG-" + SEQ.incrementAndGet(), "过渡租户", "5PAE").getId();
        mockMvc.perform(get("/api/omp/customers").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));
    }

    @Test
    void legacyMode_forgedTokenStillRejected() throws Exception {
        long tid = tenantService.createTenant("T-LEG-" + SEQ.incrementAndGet(), "过渡租户", "5PAE").getId();
        mockMvc.perform(get("/api/omp/customers")
                        .header("X-Tenant-Id", tid)
                        .header("Authorization", "Bearer forged-token-value"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALID"));
    }
}
