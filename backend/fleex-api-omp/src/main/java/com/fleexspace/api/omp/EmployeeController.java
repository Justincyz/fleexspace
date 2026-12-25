package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.EmployeeResponsibilityService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.repo.PlatformRoleRepository;
import com.fleexspace.platform.service.EmployeeService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

/**
 * OMP：员工与平台角色（WP-01）+ 员工责任面（P0011，契约 OMP v1.0.23）。
 * 员工视图不回 passwordHash；含上级/绑定客户数/直属下属数/兜底标记。
 * 停用走预览→确认两步；既有 status 端点 DISABLED 腿改走同一确认逻辑，
 * 不得绕过唯一可见/转交拦截。操作者身份：带 Bearer 令牌以令牌员工为准
 * （权限取其角色 OMP 集），无令牌为过渡期系统管理员口径（legacy 模式）。
 */
@RestController
@RequestMapping("/api/omp")
public class EmployeeController {

    private final EmployeeService employeeService;
    private final EmployeeResponsibilityService responsibilityService;
    private final AuthTokenService authTokenService;
    private final EmployeeRepository employeeRepository;
    private final PlatformRoleRepository roleRepository;

    public EmployeeController(EmployeeService employeeService,
                              EmployeeResponsibilityService responsibilityService,
                              AuthTokenService authTokenService,
                              EmployeeRepository employeeRepository,
                              PlatformRoleRepository roleRepository) {
        this.employeeService = employeeService;
        this.responsibilityService = responsibilityService;
        this.authTokenService = authTokenService;
        this.employeeRepository = employeeRepository;
        this.roleRepository = roleRepository;
    }

    public record CreateRoleRequest(@NotBlank(message = "角色名称不能为空") String name,
                                    Set<String> ompPermissions, Set<String> wmsPermissions) {
    }

    public record CreateEmployeeRequest(@NotBlank(message = "员工账号不能为空") String account,
                                        @NotBlank(message = "员工姓名不能为空") String name,
                                        @NotBlank(message = "员工密码不能为空") String password,
                                        Long roleId, Long superiorEmployeeId) {
    }

    /** 数据范围设置入参：三维各自独立，null 维 = 不改该维（服务层既有口径）。 */
    public record UpdateDataScopeRequest(Set<Long> wmsVisibleWarehouseIds,
                                         Set<Long> ompVisibleWarehouseIds,
                                         Set<Long> visibleCustomerIds) {
    }

    public record SetEmployeeStatusRequest(@NotNull(message = "员工状态不能为空") Employee.Status status) {
    }

    public record SetSuperiorRequest(Long superiorEmployeeId) {
    }

    public record SetResponsibilityFallbackRequest(
            @NotNull(message = "兜底责任管理员不能为空") Long employeeId) {
    }

    public record SetResponsibleEmployeeRequest(Long employeeId) {
    }

    public record DisableEmployeeRequest(Long transferTargetEmployeeId,
                                         Long fallbackAdministratorId) {
    }

    public record EmergencyDisableEmployeeRequest(
            @NotBlank(message = "紧急停用原因不能为空") String reason,
            Long transferTargetEmployeeId, Long fallbackAdministratorId) {
    }

    public record ResolveVacuumTodoRequest(String note) {
    }

    public record EmployeePageView(List<EmployeeResponsibilityService.EmployeeView> items,
                                   long total, int page, int size) {
    }

    public record BindingPageView(
            List<EmployeeResponsibilityService.CustomerResponsibleEmployeeView> items,
            long total, int page, int size) {
    }

    /** 平台角色候选视图（盘点 A20）：新建员工当场选角色只需 id+名称，权限集不出本面。 */
    public record RoleView(Long id, String name) {
    }

    @GetMapping("/roles")
    public ApiResponse<List<RoleView>> listRoles(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(employeeService.listRoles(tenantId).stream()
                .map(r -> new RoleView(r.getId(), r.getName()))
                .toList());
    }

    @PostMapping("/roles")
    public ApiResponse<PlatformRole> createRole(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @Valid @RequestBody CreateRoleRequest req) {
        return ApiResponse.ok(employeeService.createRole(tenantId, req.name(),
                req.ompPermissions(), req.wmsPermissions(),
                actor(tenantId, authorization).account()));
    }

    /** 平台角色详情视图（契约缺口三面）：权限集排序回读供勾选树呈现，列表候选面仍 id+name。 */
    public record RoleDetailView(Long id, String name,
                                 List<String> ompPermissions, List<String> wmsPermissions) {
        static RoleDetailView of(PlatformRole role) {
            return new RoleDetailView(role.getId(), role.getName(),
                    role.getOmpPermissions().stream().sorted().toList(),
                    role.getWmsPermissions().stream().sorted().toList());
        }
    }

    /** 角色更新入参：null 维 = 不改该项，非 null 权限集全量替换（级联展开同建角色口径）。 */
    public record UpdateRoleRequest(String name, Set<String> ompPermissions,
                                    Set<String> wmsPermissions) {
    }

    @GetMapping("/roles/{id}")
    public ApiResponse<RoleDetailView> getRole(@RequestHeader("X-Tenant-Id") Long tenantId,
                                               @PathVariable Long id) {
        return ApiResponse.ok(RoleDetailView.of(employeeService.getRole(tenantId, id)));
    }

    @PostMapping("/roles/{id}")
    public ApiResponse<RoleDetailView> updateRole(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @PathVariable Long id,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @Valid @RequestBody(required = false) UpdateRoleRequest req) {
        return ApiResponse.ok(RoleDetailView.of(employeeService.updateRole(tenantId, id,
                req == null ? null : req.name(),
                req == null ? null : req.ompPermissions(),
                req == null ? null : req.wmsPermissions(),
                actor(tenantId, authorization).account())));
    }

    /** 新建员工：响应 EmployeeView（不含 passwordHash）；superiorEmployeeId 可选。 */
    @PostMapping("/employees")
    public ApiResponse<EmployeeResponsibilityService.EmployeeView> createEmployee(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody CreateEmployeeRequest req) {
        Employee saved = employeeService.createEmployee(tenantId, req.account(), req.name(),
                req.password(), req.roleId(), req.superiorEmployeeId(),
                actor(tenantId, authorization).account());
        return ApiResponse.ok(responsibilityService.employeeView(tenantId, saved));
    }

    /** 员工列表（分页 + keyword/status/withoutSuperior/superiorEmployeeId 筛选）。 */
    @GetMapping("/employees")
    public ApiResponse<EmployeePageView> listEmployees(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Employee.Status status,
            @RequestParam(defaultValue = "false") boolean withoutSuperior,
            @RequestParam(required = false) Long superiorEmployeeId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        EmployeeService.EmployeePage result = employeeService.pageEmployees(
                tenantId, keyword, status, withoutSuperior, superiorEmployeeId, page, size);
        return ApiResponse.ok(new EmployeePageView(
                responsibilityService.employeeViews(tenantId, result.items()),
                result.total(), result.page(), result.size()));
    }

    /** 员工详情（数据范围 + 上级/绑定回读）。 */
    @GetMapping("/employees/{id}")
    public ApiResponse<EmployeeResponsibilityService.EmployeeView> getEmployee(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(responsibilityService.employeeView(
                tenantId, employeeService.getEmployeeById(tenantId, id)));
    }

    /** 员工数据范围设置（TC-WP01-002）：三维分别落值、互不影响，变更写审计。 */
    @PostMapping("/employees/{id}/data-scope")
    public ApiResponse<EmployeeResponsibilityService.EmployeeView> updateDataScope(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody UpdateDataScopeRequest req) {
        employeeService.updateDataScope(tenantId, id, req.wmsVisibleWarehouseIds(),
                req.ompVisibleWarehouseIds(), req.visibleCustomerIds(),
                actor(tenantId, authorization).account());
        return ApiResponse.ok(responsibilityService.employeeView(
                tenantId, employeeService.getEmployeeById(tenantId, id)));
    }

    /**
     * 员工启用/禁用：ENABLED 直接启用（不拉回已转交客户）；DISABLED 改走
     * P0011 确认逻辑（复检拦截，拦截回 409 且不变更状态）。
     */
    @PostMapping("/employees/{id}/status")
    public ApiResponse<EmployeeResponsibilityService.EmployeeView> setStatus(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody SetEmployeeStatusRequest req) {
        EmployeeResponsibilityService.Actor actor = actor(tenantId, authorization);
        if (req.status() == Employee.Status.DISABLED) {
            responsibilityService.disable(tenantId, id, null, null, actor);
            return ApiResponse.ok(responsibilityService.employeeView(
                    tenantId, employeeService.getEmployeeById(tenantId, id)));
        }
        return ApiResponse.ok(responsibilityService.enableEmployee(tenantId, id, actor));
    }

    // ---------------------------------------------------------------- P0011 责任面

    @PostMapping("/employees/{id}/superior")
    public ApiResponse<EmployeeResponsibilityService.EmployeeView> setSuperior(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody SetSuperiorRequest req) {
        return ApiResponse.ok(responsibilityService.setSuperior(tenantId, id,
                req == null ? null : req.superiorEmployeeId(), actor(tenantId, authorization)));
    }

    @GetMapping("/employees/responsibility-fallback")
    public ApiResponse<EmployeeResponsibilityService.ResponsibilityFallbackView> getFallback(
            @RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(responsibilityService.getFallback(tenantId));
    }

    @PostMapping("/employees/responsibility-fallback")
    public ApiResponse<EmployeeResponsibilityService.ResponsibilityFallbackView> setFallback(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody SetResponsibilityFallbackRequest req) {
        return ApiResponse.ok(responsibilityService.setFallback(
                tenantId, req.employeeId(), actor(tenantId, authorization)));
    }

    @GetMapping("/customers/{id}/responsible-employee")
    public ApiResponse<EmployeeResponsibilityService.CustomerResponsibleEmployeeView> getBinding(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(responsibilityService.getCustomerBinding(tenantId, id));
    }

    @PostMapping("/customers/{id}/responsible-employee")
    public ApiResponse<EmployeeResponsibilityService.CustomerResponsibleEmployeeView> setBinding(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody SetResponsibleEmployeeRequest req) {
        return ApiResponse.ok(responsibilityService.setCustomerBinding(tenantId, id,
                req == null ? null : req.employeeId(), actor(tenantId, authorization)));
    }

    /**
     * 员工候选集（盘点 A8）：选择器候选全量下发，不受员工列表 size=200
     * 上限截断；keyword/status 可选收窄，缺省全状态。
     */
    @GetMapping("/employees/candidates")
    public ApiResponse<List<EmployeeResponsibilityService.EmployeeView>> employeeCandidates(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Employee.Status status) {
        return ApiResponse.ok(responsibilityService.employeeCandidates(tenantId, keyword, status));
    }

    /** 绑定清单服务端分页（盘点 A7）：items/total/page/size 与员工列表同形。 */
    @GetMapping("/employee-customer-bindings")
    public ApiResponse<BindingPageView> listBindings(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) Long employeeId,
            @RequestParam(defaultValue = "false") boolean unboundOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        EmployeeResponsibilityService.BindingPage result =
                responsibilityService.pageBindings(tenantId, employeeId, unboundOnly, page, size);
        return ApiResponse.ok(new BindingPageView(
                result.items(), result.total(), result.page(), result.size()));
    }

    @GetMapping("/employees/{id}/disable-preview")
    public ApiResponse<EmployeeResponsibilityService.DisablePreview> disablePreview(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(required = false) Long transferTargetEmployeeId,
            @RequestParam(required = false) Long fallbackAdministratorId) {
        return ApiResponse.ok(responsibilityService.previewDisable(tenantId, id,
                transferTargetEmployeeId, fallbackAdministratorId, actor(tenantId, authorization)));
    }

    @PostMapping("/employees/{id}/disable")
    public ApiResponse<EmployeeResponsibilityService.DisableResult> disable(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody(required = false) DisableEmployeeRequest req) {
        return ApiResponse.ok(responsibilityService.disable(tenantId, id,
                req == null ? null : req.transferTargetEmployeeId(),
                req == null ? null : req.fallbackAdministratorId(),
                actor(tenantId, authorization)));
    }

    @PostMapping("/employees/{id}/emergency-disable")
    public ApiResponse<EmployeeResponsibilityService.DisableResult> emergencyDisable(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody EmergencyDisableEmployeeRequest req) {
        return ApiResponse.ok(responsibilityService.emergencyDisable(tenantId, id, req.reason(),
                req.transferTargetEmployeeId(), req.fallbackAdministratorId(),
                actor(tenantId, authorization)));
    }

    @GetMapping("/responsibility-vacuum-todos")
    public ApiResponse<List<EmployeeResponsibilityService.VacuumTodoView>> listVacuumTodos(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long employeeId) {
        return ApiResponse.ok(responsibilityService.listVacuumTodos(
                tenantId, status, employeeId, actor(tenantId, authorization)));
    }

    @PostMapping("/responsibility-vacuum-todos/{id}/resolve")
    public ApiResponse<EmployeeResponsibilityService.VacuumTodoView> resolveVacuumTodo(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody(required = false) ResolveVacuumTodoRequest req) {
        return ApiResponse.ok(responsibilityService.resolveVacuumTodo(tenantId, id,
                req == null ? null : req.note(), actor(tenantId, authorization)));
    }

    /** 操作者解析：Bearer 令牌 → 员工 + 角色 OMP 权限集；无令牌 → 过渡期系统管理员。 */
    private EmployeeResponsibilityService.Actor actor(Long tenantId, String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            String token = authorization.substring("Bearer ".length()).trim();
            if (!token.isEmpty()) {
                AuthTokenService.AuthPrincipal principal = authTokenService.resolve(token);
                if (!tenantId.equals(principal.tenantId())) {
                    throw new BizException(ErrorCode.FORBIDDEN, "令牌租户与请求租户不一致");
                }
                Employee employee = employeeRepository
                        .findByTenantIdAndId(tenantId, principal.principalId())
                        .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
                Set<String> permissions = Set.of();
                if (employee.getRoleId() != null) {
                    permissions = roleRepository.findByTenantIdAndId(tenantId, employee.getRoleId())
                            .map(PlatformRole::getOmpPermissions).orElse(Set.of());
                }
                return new EmployeeResponsibilityService.Actor(
                        employee.getId(), employee.getAccount(), false, permissions);
            }
        }
        return EmployeeResponsibilityService.Actor.system();
    }
}
