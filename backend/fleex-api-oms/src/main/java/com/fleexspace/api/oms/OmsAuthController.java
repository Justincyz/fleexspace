package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.masterdata.service.OmsStagedLoginService;
import com.fleexspace.masterdata.service.SessionAssemblyService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * OMS：登录/登出。后续业务请求以 Authorization: Bearer 携带正式令牌，
 * 账号身份以令牌为准（account 参数改为核对）。
 *
 * <p>安全轮·鉴权缺口补齐（frontend/README §16.9 缺口①②）：
 * GET /me 凭令牌回会话装配（账号/客户/角色菜单权限/仓库范围，见 SessionAssemblyService）；
 * GET /menus（后端菜单↔权限目录权威映射包）：凭令牌回按当前账号过滤的权威菜单树
 * （管理员直通全量、子账号按角色菜单权限集过滤，MenuCatalog 权威目录），前端本地
 * menu-catalog.ts 对应表自此退役为消费方；
 * /login/begin、/login/change-password、/login/verify 三个公开端点把服务层多阶段链
 * （OmsSessionService：强制改密/二次验证/设备信任）暴露为 REST（见 OmsStagedLoginService），
 * 响应 StageView 以 stage 区分阶段，前端可页内续走。
 *
 * <p>OMS 单步登录口径收敛（总控裁定，2026-12-07）：POST /login 不再走
 * OmsAuthService 单步直发令牌——那等于对普通账号绕过新设备二次验证，与多阶段链
 * 并存自相矛盾。/login 改为内部委托多阶段链的 begin 语义，响应与 /login/begin
 * 同形（StageView）：设备已信任/无需验证时 stage=SUCCESS 并带正式令牌（一步到位，
 * 调用方无感）；stage=MUST_CHANGE_PASSWORD / VERIFICATION_REQUIRED 时不发令牌、
 * 只回阶段信息，调用方转 /login/change-password、/login/verify 续走。密码校验与
 * 停用拦截顺序沿链本体既有口径不变（AUTH_FAILED / ACCOUNT_DISABLED 文案与顺序
 * 原文保留，停用拦截在密码之后、验证发起之前，见开发文档 §33）。
 * 旧 LoginView{account,type,customerId,token,expiresAt} 就此退役：account/token
 * 由 StageView 同名字段承接，type/customerId 改由 /me 会话装配提供，expiresAt
 * 不再随登录响应下发。
 */
@RestController
@RequestMapping("/api/oms/auth")
public class OmsAuthController {

    private final AuthTokenService authTokenService;
    private final SessionAssemblyService sessionAssemblyService;
    private final OmsStagedLoginService stagedLoginService;

    public OmsAuthController(AuthTokenService authTokenService,
                             SessionAssemblyService sessionAssemblyService,
                             OmsStagedLoginService stagedLoginService) {
        this.authTokenService = authTokenService;
        this.sessionAssemblyService = sessionAssemblyService;
        this.stagedLoginService = stagedLoginService;
    }

    public record LoginRequest(@NotBlank(message = "账号不能为空") String account, @NotBlank(message = "密码不能为空") String password, String deviceId) {
    }

    public record ChangePasswordRequest(@NotBlank(message = "账号不能为空") String account, @NotBlank(message = "原密码不能为空") String oldPassword,
                                        @NotBlank(message = "新密码不能为空") String newPassword, String deviceId) {
    }

    public record VerifyRequest(@NotNull(message = "验证挑战不能为空") Long challengeId, @NotBlank(message = "验证码不能为空") String code) {
    }

    /**
     * 单步登录（收敛口径）：内部委托多阶段链 begin——SUCCESS 带正式令牌一步到位；
     * MUST_CHANGE_PASSWORD / VERIFICATION_REQUIRED 不发令牌，调用方按 stage 转分阶段端点续走。
     */
    @PostMapping("/login")
    public ApiResponse<OmsStagedLoginService.StageView> login(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                              @Valid @RequestBody LoginRequest req) {
        return ApiResponse.ok(stagedLoginService.begin(tenantId, req.account(), req.password(), req.deviceId()));
    }

    @GetMapping("/me")
    public ApiResponse<SessionAssemblyService.OmsMeView> me(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return ApiResponse.ok(sessionAssemblyService.omsMe(bearerToken(authorization)));
    }

    @GetMapping("/menus")
    public ApiResponse<SessionAssemblyService.MenuView> menus(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return ApiResponse.ok(sessionAssemblyService.omsMenus(bearerToken(authorization)));
    }

    /** 多阶段登录·第一步：密码校验后回阶段（MUST_CHANGE_PASSWORD / VERIFICATION_REQUIRED / SUCCESS）。 */
    @PostMapping("/login/begin")
    public ApiResponse<OmsStagedLoginService.StageView> beginLogin(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                   @Valid @RequestBody LoginRequest req) {
        return ApiResponse.ok(stagedLoginService.begin(tenantId, req.account(), req.password(), req.deviceId()));
    }

    /** 多阶段登录·强制改密：凭账号 + 旧密码完成改密，随后按设备信任状态回阶段（改密成功才签发正式令牌）。 */
    @PostMapping("/login/change-password")
    public ApiResponse<OmsStagedLoginService.StageView> changePassword(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                         @Valid @RequestBody ChangePasswordRequest req) {
        return ApiResponse.ok(stagedLoginService.changePassword(
                tenantId, req.account(), req.oldPassword(), req.newPassword(), req.deviceId()));
    }

    /** 多阶段登录·二次验证：提交挑战验证码，对码通过签发正式令牌并信任该设备。 */
    @PostMapping("/login/verify")
    public ApiResponse<OmsStagedLoginService.StageView> verify(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                @Valid @RequestBody VerifyRequest req) {
        return ApiResponse.ok(stagedLoginService.verify(tenantId, req.challengeId(), req.code()));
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
