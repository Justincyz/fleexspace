package com.fleexspace.api.wms;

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
 * WMS：员工登录/登出（安全轮 2026-12-07）。与 OMP 同一员工账号体系，按 WMS 端角色权限校验；
 * 员工令牌在 OMP/WMS 两端通用（领星顶左切换同会话口径），签发端记录在会话上。
 * GET /me（安全轮·鉴权缺口补齐）：凭令牌回 WMS 端会话装配（身份/角色与 WMS 权限集/
 * WMS 可见仓/可见客户，口径见 SessionAssemblyService）。
 * GET /menus（后端菜单↔权限目录权威映射包）：凭令牌回按当前账号 WMS 权限集过滤的
 * 权威菜单树（MenuCatalog 权威目录），前端本地 menu-catalog.ts 对应表自此退役为消费方。
 */
@RestController
@RequestMapping("/api/wms/auth")
public class WmsAuthController {

    private final EmployeeAuthService employeeAuthService;
    private final AuthTokenService authTokenService;
    private final SessionAssemblyService sessionAssemblyService;

    public WmsAuthController(EmployeeAuthService employeeAuthService, AuthTokenService authTokenService,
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
                tenantId, req.account(), req.password(), AuthSession.ClientEnd.WMS, req.deviceId());
        return ApiResponse.ok(new TokenView(issued.rawToken(), issued.expiresAt(),
                req.account(), AuthSession.ClientEnd.WMS.name()));
    }

    @GetMapping("/me")
    public ApiResponse<SessionAssemblyService.EmployeeMeView> me(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return ApiResponse.ok(sessionAssemblyService.employeeMe(
                bearerToken(authorization), AuthSession.ClientEnd.WMS));
    }

    @GetMapping("/menus")
    public ApiResponse<SessionAssemblyService.MenuView> menus(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return ApiResponse.ok(sessionAssemblyService.employeeMenus(
                bearerToken(authorization), AuthSession.ClientEnd.WMS));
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
