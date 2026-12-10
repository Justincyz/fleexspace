package com.fleexspace.app;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMS 处置状态配置只读面·严格令牌口径（契约 OMS v1.0.17）：
 * 关闭鉴权过渡开关（legacy-header-mode=false，与 AuthMenusTest 同先例）后，
 * GET /api/oms/disposition-states 无令牌回 401——处置状态配置虽为租户级目录数据，
 * 仍受统一令牌过滤器把守，不因只读而裸奔。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.security.legacy-header-mode=false")
class OmsDispositionStateAuthTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mockMvc;

    @Test
    void omsDispositionStates_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/api/oms/disposition-states"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/oms/disposition-states").param("scope", "EXCEPTION_PARCEL"))
                .andExpect(status().isUnauthorized());
    }
}
