package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

/**
 * OMS：系统设置 → 账号管理 / 角色管理（OMS 账号/角色管理 REST 面补齐包，契约 OMS v1.0.12）。
 * QA 自动化 B8 缺口②：OMS 子账号/角色管理此前整面只有服务层（OmsAccountService /
 * OmsRoleService），QA 只能以 DbTool 夹具造形。本控制器把既有服务层开成 REST 面，
 * 业务口径一字未改（建号角色不能为空 TC-WP01-003、重置强制改密链 TC-WP01-008、
 * 仓库范围只收窄数据口径 TC-WP01-004、D0004 等）。
 *
 * <p>范围守卫（逐项钉死）：
 * <ul>
 *   <li>操作者由 account 参数解析（令牌过滤器已核对 account 与令牌身份一致）；
 *       操作者必须是<b>客户管理员账号</b>——账号管理是管理员专属面，子账号一律
 *       403 FORBIDDEN（与 OmsOutboundAccessGuard「管理员直通」的反面：管理动作不随
 *       子账号角色放行）；</li>
 *   <li>管理范围恒为操作者所属客户：端点不接受客户端自报 customerId，他客户的
 *       角色/账号按不存在处理（404），从结构上杜绝跨客户管理；</li>
 *   <li>账号视图不回 passwordHash（哈希永不出服务端）。</li>
 * </ul>
 */
@RestController
public class OmsAccountAdminController {

    private final OmsAccountService accountService;
    private final OmsRoleService roleService;

    public OmsAccountAdminController(OmsAccountService accountService, OmsRoleService roleService) {
        this.accountService = accountService;
        this.roleService = roleService;
    }

    /** 账号管理视图：账号自身字段全量（F5 口径），唯独不含密码哈希。 */
    public record OmsAccountView(Long id, String account, String type, Long customerId, Long omsRoleId,
                                 String email, String phone, boolean enabled, boolean mustChangePassword,
                                 boolean warehouseScopeAll, Set<Long> warehouseIds) {
    }

    public record CreateRoleRequest(@NotBlank(message = "角色名称不能为空") String name, Set<String> menuPermissions) {
    }

    /** 改角色入参：name / menuPermissions 为 null 表示不改该项（服务层口径）。 */
    public record UpdateRoleRequest(String name, Set<String> menuPermissions) {
    }

    /**
     * 建子账号入参：omsRoleId 故意不加 @NotNull——「角色不能为空」有定案错误码
     * ROLE_REQUIRED 与原文（TC-WP01-003），由服务层守卫承接，DTO 先行拦截会把
     * VALIDATION_FAILED 盖到定案口径上（同 F14 空绑定守卫先例）。
     */
    public record CreateSubAccountRequest(@NotBlank(message = "账号不能为空") String account, @NotBlank(message = "密码不能为空") String password,
                                          Long omsRoleId, String email, String phone,
                                          Boolean warehouseScopeAll, Set<Long> warehouseIds) {
    }

    public record ResetPasswordRequest(@NotBlank(message = "新密码不能为空") String newPassword) {
    }

    public record WarehouseScopeRequest(@NotNull(message = "仓库范围不能为空") Boolean scopeAll, Set<Long> warehouseIds) {
    }

    public record AccountStatusRequest(@NotNull(message = "启用状态不能为空") Boolean enabled) {
    }

    // ---------------------------------------------------------------- 角色管理

    @GetMapping("/api/oms/roles")
    public ApiResponse<List<OmsRole>> listRoles(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestParam String account) {
        OmsAccount operator = requireAdmin(tenantId, account);
        return ApiResponse.ok(roleService.listRoles(tenantId, operator.getCustomerId()));
    }

    @PostMapping("/api/oms/roles")
    public ApiResponse<OmsRole> createRole(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestParam String account,
                                           @Valid @RequestBody CreateRoleRequest req) {
        OmsAccount operator = requireAdmin(tenantId, account);
        return ApiResponse.ok(roleService.createRole(tenantId, operator.getCustomerId(),
                req.name(), req.menuPermissions(), operator.getAccount()));
    }

    @GetMapping("/api/oms/roles/{id}")
    public ApiResponse<OmsRole> getRole(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestParam String account,
                                        @PathVariable Long id) {
        OmsAccount operator = requireAdmin(tenantId, account);
        return ApiResponse.ok(roleService.getRoleForCustomer(tenantId, operator.getCustomerId(), id));
    }

    @PostMapping("/api/oms/roles/{id}")
    public ApiResponse<OmsRole> updateRole(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestParam String account,
                                           @PathVariable Long id,
                                           @Valid @RequestBody UpdateRoleRequest req) {
        OmsAccount operator = requireAdmin(tenantId, account);
        return ApiResponse.ok(roleService.updateRole(tenantId, operator.getCustomerId(), id,
                req.name(), req.menuPermissions(), operator.getAccount()));
    }

    // ---------------------------------------------------------------- 子账号管理

    @GetMapping("/api/oms/accounts")
    public ApiResponse<List<OmsAccountView>> listAccounts(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                          @RequestParam String account) {
        OmsAccount operator = requireAdmin(tenantId, account);
        return ApiResponse.ok(accountService.listAccounts(tenantId, operator.getCustomerId())
                .stream().map(OmsAccountAdminController::view).toList());
    }

    @PostMapping("/api/oms/accounts")
    public ApiResponse<OmsAccountView> createSubAccount(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                        @RequestParam String account,
                                                        @Valid @RequestBody CreateSubAccountRequest req) {
        OmsAccount operator = requireAdmin(tenantId, account);
        OmsAccount created = accountService.createSubAccount(tenantId, operator.getCustomerId(),
                req.account(), req.password(), req.omsRoleId(), req.email(), req.phone(),
                req.warehouseScopeAll() == null || req.warehouseScopeAll(), req.warehouseIds());
        return ApiResponse.ok(view(created));
    }

    @GetMapping("/api/oms/accounts/{targetAccount}")
    public ApiResponse<OmsAccountView> getSubAccount(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestParam String account,
                                                     @PathVariable String targetAccount) {
        OmsAccount operator = requireAdmin(tenantId, account);
        return ApiResponse.ok(view(requireOwnCustomerAccount(tenantId, operator, targetAccount)));
    }

    /**
     * 子账号密码重置（TC-WP01-008）：走既有重置口径——换哈希 + 置强制改密标记，
     * 重置后首次登录走强制改密 → 新设备二次验证链，一次生效。
     */
    @PostMapping("/api/oms/accounts/{targetAccount}/reset-password")
    public ApiResponse<OmsAccountView> resetPassword(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestParam String account,
                                                     @PathVariable String targetAccount,
                                                     @Valid @RequestBody ResetPasswordRequest req) {
        OmsAccount operator = requireAdmin(tenantId, account);
        requireOwnCustomerAccount(tenantId, operator, targetAccount);
        accountService.resetPassword(tenantId, targetAccount, req.newPassword(), operator.getAccount());
        return ApiResponse.ok(view(accountService.getAccount(tenantId, targetAccount)));
    }

    /** 子账号仓库数据范围设置（TC-WP01-004 设置腿）：只改数据口径，不动角色与菜单（规格 §8.2）。 */
    @PostMapping("/api/oms/accounts/{targetAccount}/warehouse-scope")
    public ApiResponse<OmsAccountView> updateWarehouseScope(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                            @RequestParam String account,
                                                            @PathVariable String targetAccount,
                                                            @Valid @RequestBody WarehouseScopeRequest req) {
        OmsAccount operator = requireAdmin(tenantId, account);
        requireOwnCustomerAccount(tenantId, operator, targetAccount);
        accountService.updateWarehouseScope(tenantId, targetAccount, req.scopeAll(),
                req.warehouseIds(), operator.getAccount());
        return ApiResponse.ok(view(accountService.getAccount(tenantId, targetAccount)));
    }

    /**
     * 子账号停用/启用：停用即失效（会话校验链逐请求复查 enabled，与客户停用同口径）。
     * 管理员账号本身不可在此停用——客户启停走 OMP 客户状态流转，避免管理入口自锁。
     */
    @PostMapping("/api/oms/accounts/{targetAccount}/status")
    public ApiResponse<OmsAccountView> setStatus(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @RequestParam String account,
                                                 @PathVariable String targetAccount,
                                                 @Valid @RequestBody AccountStatusRequest req) {
        OmsAccount operator = requireAdmin(tenantId, account);
        OmsAccount target = requireOwnCustomerAccount(tenantId, operator, targetAccount);
        if (Boolean.FALSE.equals(req.enabled()) && target.getType() == OmsAccount.Type.ADMIN) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "管理员账号不可在此停用，客户启停请走 OMP 客户状态流转");
        }
        return ApiResponse.ok(view(accountService.setEnabled(tenantId, targetAccount,
                req.enabled(), operator.getAccount())));
    }

    // ---------------------------------------------------------------- 守卫与视图

    /**
     * 操作者守卫：账号不存在 → ACCOUNT_NOT_FOUND（服务层既有口径）；
     * 非管理员账号 → 403 FORBIDDEN（账号管理为客户管理员专属面）。
     */
    private OmsAccount requireAdmin(Long tenantId, String account) {
        OmsAccount operator = accountService.getAccount(tenantId, account);
        if (operator.getType() != OmsAccount.Type.ADMIN) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅客户管理员账号可管理子账号与角色");
        }
        return operator;
    }

    /** 目标账号须属操作者客户：跨客户按账号不存在处理（ACCOUNT_NOT_FOUND），不泄露他客户账号存在性。 */
    private OmsAccount requireOwnCustomerAccount(Long tenantId, OmsAccount operator, String targetAccount) {
        OmsAccount target = accountService.getAccount(tenantId, targetAccount);
        if (!target.getCustomerId().equals(operator.getCustomerId())) {
            throw new BizException(ErrorCode.ACCOUNT_NOT_FOUND, "账号不存在: " + targetAccount);
        }
        return target;
    }

    static OmsAccountView view(OmsAccount acc) {
        return new OmsAccountView(acc.getId(), acc.getAccount(), acc.getType().name(), acc.getCustomerId(),
                acc.getOmsRoleId(), acc.getEmail(), acc.getPhone(), acc.isEnabled(),
                acc.isMustChangePassword(), acc.isWarehouseScopeAll(), acc.getWarehouseIds());
    }
}
