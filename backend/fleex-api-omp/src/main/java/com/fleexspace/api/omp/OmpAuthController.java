package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.masterdata.service.EmployeeAuthService;
import com.fleexspace.masterdata.service.SessionAssemblyService;
import com.fleexspace.platform.domain.AuthSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * OMP：员工登录/登出（安全轮 2026-12-07）。登录为公开端点（X-Tenant-Id 仅作租户定位）；
 * 成功签发不透明服务端会话令牌，后续业务请求以 Authorization: Bearer 携带，身份以令牌为准。
 * GET /me（安全轮·鉴权缺口补齐）：凭令牌回 OMP 端会话装配（身份/角色与 OMP 权限集/
 * OMP 可见仓/可见客户，口径见 SessionAssemblyService），供前端以服务端下发替换过渡装配。
 * GET /menus（后端菜单↔权限目录权威映射包）：凭令牌回按当前账号 OMP 权限集过滤的
 * 权威菜单树 + 页内入口键可见性（MenuCatalog 权威目录），前端本地 menu-catalog.ts
 * 对应表自此退役为消费方。
 */
@RestController
@RequestMapping("/api/omp/auth")
public class OmpAuthController {

    private final EmployeeAuthService employeeAuthService;
    private final AuthTokenService authTokenService;
    private final SessionAssemblyService sessionAssemblyService;

    public OmpAuthController(EmployeeAuthService employeeAuthService, AuthTokenService authTokenService,
                             SessionAssemblyService sessionAssemblyService) {
        this.employeeAuthService = employeeAuthService;
        this.authTokenService = authTokenService;
        this.sessionAssemblyService = sessionAssemblyService;
    }

    public record LoginRequest(@NotBlank(message = "账号不能为空") String account, @NotBlank(message = "密码不能为空") String password, String deviceId) {
    }

    public record TokenView(String token, Instant expiresAt, String account, String end) {
    }

    @PostMapping("/login")
    public ApiResponse<TokenView> login(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @Valid @RequestBody LoginRequest req) {
        AuthTokenService.IssuedToken issued = employeeAuthService.login(
                tenantId, req.account(), req.password(), AuthSession.ClientEnd.OMP, req.deviceId());
        return ApiResponse.ok(new TokenView(issued.rawToken(), issued.expiresAt(),
                req.account(), AuthSession.ClientEnd.OMP.name()));
    }

    @GetMapping("/me")
    public ApiResponse<SessionAssemblyService.EmployeeMeView> me(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return ApiResponse.ok(sessionAssemblyService.employeeMe(
                bearerToken(authorization), AuthSession.ClientEnd.OMP));
    }

    @GetMapping("/menus")
    public ApiResponse<SessionAssemblyService.MenuView> menus(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return ApiResponse.ok(sessionAssemblyService.employeeMenus(
                bearerToken(authorization), AuthSession.ClientEnd.OMP));
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        authTokenService.logout(bearerToken(authorization));
        return ApiResponse.ok();
    }

    static String bearerToken(String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            return authorization.substring("Bearer ".length()).trim();
        }
        return null;
    }
}
