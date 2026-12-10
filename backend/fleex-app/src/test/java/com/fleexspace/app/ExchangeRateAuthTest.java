package com.fleexspace.app;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 系统设置面补齐包（TC-WP01-014 汇率腿）·严格令牌口径：
 * 关闭鉴权过渡开关（legacy-header-mode=false，与 OmsDispositionStateAuthTest 同先例）后，
 * 汇率管理读写面无令牌一律回 401——系统设置不因属配置面而裸奔。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "fleex.security.legacy-header-mode=false")
class ExchangeRateAuthTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mockMvc;

    @Test
    void exchangeRates_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/api/omp/exchange-rates"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/omp/exchange-rates/operation-logs"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/omp/exchange-rates")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromCurrency\":\"USD\",\"toCurrency\":\"EUR\",\"rate\":0.92}"))
                .andExpect(status().isUnauthorized());
    }
}
