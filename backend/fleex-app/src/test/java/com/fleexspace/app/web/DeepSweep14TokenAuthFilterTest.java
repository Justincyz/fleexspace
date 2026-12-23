package com.fleexspace.app.web;

import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.platform.domain.AuthSession;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十四轮·后端（backend/README §140）：权限/租户隔离复查——OMS customerId
 * 自报守卫的浮点写法绕过（body {"customerId":999.0} 此前守卫回 null 放行，
 * 下游 Jackson 将浮点强制为 Long 999，跨客户守卫被绕过）。
 */
class DeepSweep14TokenAuthFilterTest {

    private TokenAuthFilter filter() {
        AuthTokenService stub = new AuthTokenService(null, null, null, null, null, null, 12) {
            @Override
            public AuthPrincipal resolve(String rawToken) {
                return new AuthPrincipal(1L, AuthSession.PrincipalType.OMS_ACCOUNT, 7L,
                        "cust-a", 123L, AuthSession.ClientEnd.OMS, 9L);
            }
        };
        return new TokenAuthFilter(stub, false);
    }

    private MockHttpServletResponse run(String body, AtomicBoolean chainRan) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/oms/inbound-orders");
        request.setRequestURI("/api/oms/inbound-orders");
        request.addHeader("Authorization", "Bearer token");
        request.setContentType("application/json");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> chainRan.set(true);
        filter().doFilterInternal(request, response, chain);
        return response;
    }

    @Test
    void floatCustomerIdOfOtherCustomer_rejected403() throws Exception {
        AtomicBoolean chainRan = new AtomicBoolean(false);
        MockHttpServletResponse response = run("{\"customerId\":999.0}", chainRan);
        assertEquals(403, response.getStatus(), "浮点写法他客户 id 必须 403");
        assertFalse(chainRan.get(), "越权请求不得进入下游");
    }

    @Test
    void floatCustomerIdOfOwnCustomer_passes() throws Exception {
        AtomicBoolean chainRan = new AtomicBoolean(false);
        MockHttpServletResponse response = run("{\"customerId\":123.0}", chainRan);
        assertTrue(chainRan.get(), "本客户浮点写法应放行");
        assertEquals(200, response.getStatus());
    }
}
