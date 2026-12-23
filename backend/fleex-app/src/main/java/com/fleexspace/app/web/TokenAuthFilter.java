package com.fleexspace.app.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.platform.domain.AuthSession;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * REST 令牌鉴权过滤器（安全轮 2026-12-07）：
 * 业务端点（/api/**，公开清单除外）默认要求 Authorization: Bearer 令牌；
 * 身份（租户/账号/范围）一律从令牌解析——请求包装器以令牌租户覆写 X-Tenant-Id 头，
 * 客户端自报的租户头不再被信任；OMS 端 account 参数改为与令牌账号核对，不一致按越权口径 403。
 *
 * <p>过渡开关 fleex.security.legacy-header-mode（默认关）：开启时无令牌请求按骨架期口径
 * （X-Tenant-Id 头 + account 参数）放行，仅供 dev profile 与自动化/联调脚本过渡；
 * 生产口径保持关闭（令牌必填）。
 *
 * <p>公开清单：三端登录端点（POST /api/{omp,wms,oms}/auth/login）、OMS 多阶段登录链端点
 * （POST /api/oms/auth/login/begin|change-password|verify，正式令牌签发前的登录阶段）
 * 与健康检查（/actuator/** 不在本过滤器范围）。
 */
@Component
public class TokenAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TokenAuthFilter.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TENANT_HEADER = "X-Tenant-Id";
    /** 解析出的身份挂在请求属性上，供控制器/后续环节取用 */
    public static final String PRINCIPAL_ATTRIBUTE = "com.fleexspace.auth.principal";

    private static final List<String> PUBLIC_PATHS = List.of(
            "/api/omp/auth/login", "/api/wms/auth/login", "/api/oms/auth/login",
            // OMS 多阶段登录链（安全轮·鉴权缺口补齐）：改密/验证发生在正式令牌签发之前，同属登录阶段公开端点
            "/api/oms/auth/login/begin", "/api/oms/auth/login/change-password", "/api/oms/auth/login/verify");

    private final AuthTokenService authTokenService;
    private final boolean legacyHeaderMode;

    public TokenAuthFilter(AuthTokenService authTokenService,
                           @Value("${fleex.security.legacy-header-mode:false}") boolean legacyHeaderMode) {
        this.authTokenService = authTokenService;
        this.legacyHeaderMode = legacyHeaderMode;
        if (legacyHeaderMode) {
            log.warn("fleex.security.legacy-header-mode=ON：无令牌请求按骨架期口径放行（仅限过渡环境，生产须关闭）");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        if ("POST".equals(request.getMethod()) && PUBLIC_PATHS.contains(path)) {
            chain.doFilter(request, response);
            return;
        }
        String rawToken = bearerToken(request.getHeader("Authorization"));
        if (rawToken == null) {
            if (legacyHeaderMode) {
                chain.doFilter(request, response);
                return;
            }
            writeError(response, HttpStatus.UNAUTHORIZED, ErrorCode.SESSION_INVALID,
                    "未携带令牌，请先登录");
            return;
        }
        AuthTokenService.AuthPrincipal principal;
        try {
            principal = authTokenService.resolve(rawToken);
        } catch (BizException ex) {
            writeError(response, statusOf(ex.errorCode()), ex.errorCode(), ex.getMessage());
            return;
        }
        if (!endMatches(path, principal)) {
            writeError(response, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, "令牌与当前端不匹配");
            return;
        }
        HttpServletRequest effective = request;
        if (path.startsWith("/api/oms/")) {
            String accountParam = request.getParameter("account");
            if (accountParam != null && !accountParam.equals(principal.account())) {
                writeError(response, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN,
                        "account 参数与令牌身份不一致");
                return;
            }
            // 深挖二轮：customerId 自报守卫（同 account 口径）——令牌已定归属客户，
            // query/body 自报他客户 id 一律 403，堵同租户跨客户读流水/账单/密钥、替他客户建单。
            String customerParam = request.getParameter("customerId");
            // 深挖十四轮：数值归一比较——"0123" 与 123 同值不误拦，非法数值自报同越权口径 403
            if (customerParam != null && !customerParam.isBlank()
                    && !sameCustomerId(customerParam.trim(), principal.customerId())) {
                writeError(response, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN,
                        "customerId 参数与令牌归属客户不一致");
                return;
            }
            if (isJsonBodyMethod(request)) {
                byte[] body = request.getInputStream().readAllBytes();
                Long bodyCustomerId = topLevelCustomerId(body);
                if (bodyCustomerId != null && !bodyCustomerId.equals(principal.customerId())) {
                    writeError(response, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN,
                            "customerId 参数与令牌归属客户不一致");
                    return;
                }
                effective = new CachedBodyRequestWrapper(request, body);
            }
        }
        request.setAttribute(PRINCIPAL_ATTRIBUTE, principal);
        chain.doFilter(new TenantHeaderRequestWrapper(effective, String.valueOf(principal.tenantId())), response);
    }

    private boolean endMatches(String path, AuthTokenService.AuthPrincipal principal) {
        if (path.startsWith("/api/oms/")) {
            return principal.principalType() == AuthSession.PrincipalType.OMS_ACCOUNT;
        }
        // OMP/WMS 同一员工账号体系：员工令牌两端通用（领星顶左切换同会话口径）
        return principal.principalType() == AuthSession.PrincipalType.EMPLOYEE;
    }

    private static HttpStatus statusOf(ErrorCode code) {
        return switch (code) {
            case AUTH_FAILED, SESSION_INVALID -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN, ACCOUNT_DISABLED, ACCOUNT_PENDING_ACTIVATION -> HttpStatus.FORBIDDEN;
            case NOT_FOUND, ACCOUNT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            default -> HttpStatus.BAD_REQUEST;
        };
    }

    private void writeError(HttpServletResponse response, HttpStatus status,
                            ErrorCode code, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(MAPPER.writeValueAsString(
                ApiResponse.error(code.code(), message)));
    }

    private static boolean isJsonBodyMethod(HttpServletRequest request) {
        String method = request.getMethod();
        if (!("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method))) {
            return false;
        }
        String contentType = request.getContentType();
        return contentType != null && contentType.toLowerCase().contains("application/json");
    }

    private static boolean sameCustomerId(String raw, Long principalCustomerId) {
        try {
            return principalCustomerId != null && Long.parseLong(raw) == principalCustomerId;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * JSON body 顶层 customerId（数值或数字串）；无该字段/解析失败回 null 交下游校验，不在此误拦。
     * 深挖十四轮：浮点写法（999.0/999.5）同数值口径——下游 Jackson 将浮点强制为 Long
     * （截断），守卫只认整数会放行他客户 id 绕过跨客户隔离，故一切数值节点取 longValue 比对。
     */
    private static Long topLevelCustomerId(byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node = MAPPER.readTree(body).get("customerId");
            if (node == null || node.isNull()) {
                return null;
            }
            if (node.isNumber()) {
                return node.longValue();
            }
            if (node.isTextual() && !node.asText().isBlank()) {
                return Long.valueOf(node.asText().trim());
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 已读 body 的回放包装：守卫读过一遍后，下游仍能完整读到原始字节。 */
    private static final class CachedBodyRequestWrapper extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequestWrapper(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public jakarta.servlet.ServletInputStream getInputStream() {
            java.io.ByteArrayInputStream in = new java.io.ByteArrayInputStream(body);
            return new jakarta.servlet.ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(jakarta.servlet.ReadListener readListener) {
                    throw new UnsupportedOperationException();
                }
            };
        }

        @Override
        public java.io.BufferedReader getReader() {
            return new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.ByteArrayInputStream(body), java.nio.charset.StandardCharsets.UTF_8));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }

    private static String bearerToken(String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            String token = authorization.substring("Bearer ".length()).trim();
            return token.isEmpty() ? null : token;
        }
        return null;
    }

    /** 以令牌租户覆写 X-Tenant-Id：下游控制器读到的租户恒为令牌身份，客户端自报值被忽略。 */
    private static final class TenantHeaderRequestWrapper extends HttpServletRequestWrapper {

        private final String tenantId;

        TenantHeaderRequestWrapper(HttpServletRequest request, String tenantId) {
            super(request);
            this.tenantId = tenantId;
        }

        @Override
        public String getHeader(String name) {
            if (TENANT_HEADER.equalsIgnoreCase(name)) {
                return tenantId;
            }
            return super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (TENANT_HEADER.equalsIgnoreCase(name)) {
                return Collections.enumeration(List.of(tenantId));
            }
            return super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = Collections.list(super.getHeaderNames());
            if (names.stream().noneMatch(TENANT_HEADER::equalsIgnoreCase)) {
                names.add(TENANT_HEADER);
            }
            return Collections.enumeration(names);
        }
    }
}
