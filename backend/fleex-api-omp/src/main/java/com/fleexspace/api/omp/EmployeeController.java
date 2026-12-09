package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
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
 * OMP：员工与平台角色（WP-01）。
 * OMS 账号/角色管理 REST 面补齐包（契约 OMP v1.0.12）续增员工管理面三腿——
 * QA 自动化 B8 缺口②同簇：员工数据范围（TC-WP01-002）与员工禁用（TC-WP01-011）
 * 此前只有服务层（EmployeeService.updateDataScope / setEmployeeStatus）。
 * 员工列表端点（契约 OMP v1.0.15）：账号簇前端包登记缺口——此前只有建员工与
 * 详情面，前端 real 模式只能按 ID 直查过渡；本端点补分页列表（keyword/status
 * 可选筛选），前端 EmployeesView 自此可升级为列表呈现。
 * 员工视图不回 passwordHash（哈希永不出服务端）。
 */
@RestController
@RequestMapping("/api/omp")
public class EmployeeController {

    private final EmployeeService employeeService;

    public EmployeeController(EmployeeService employeeService) {
        this.employeeService = employeeService;
    }

    public record CreateRoleRequest(@NotBlank(message = "角色名称不能为空") String name, Set<String> ompPermissions, Set<String> wmsPermissions) {
    }

    public record CreateEmployeeRequest(@NotBlank(message = "员工账号不能为空") String account, @NotBlank(message = "员工姓名不能为空") String name,
                                        @NotBlank(message = "员工密码不能为空") String password, Long roleId) {
    }

    /** 员工管理视图：身份 + 状态 + 数据范围三维（规格 §8.2），不含密码哈希。 */
    public record EmployeeView(Long id, String account, String name, String status, Long roleId,
                               Set<Long> wmsVisibleWarehouseIds, Set<Long> ompVisibleWarehouseIds,
                               Set<Long> visibleCustomerIds) {
    }

    /** 数据范围设置入参：三维各自独立，null 维 = 不改该维（服务层既有口径）。 */
    public record UpdateDataScopeRequest(Set<Long> wmsVisibleWarehouseIds,
                                         Set<Long> ompVisibleWarehouseIds,
                                         Set<Long> visibleCustomerIds) {
    }

    public record SetEmployeeStatusRequest(@NotNull(message = "员工状态不能为空") Employee.Status status) {
    }

    @PostMapping("/roles")
    public ApiResponse<PlatformRole> createRole(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @Valid @RequestBody CreateRoleRequest req) {
        return ApiResponse.ok(employeeService.createRole(tenantId, req.name(), req.ompPermissions(), req.wmsPermissions()));
    }

    /**
     * 新建员工：响应收口为 EmployeeView（主数据 REST 面补齐包，总控裁定 2026-12-08）——
     * 此前直回实体含 passwordHash 字段，哈希永不出服务端，本端点与回读面统一走 View。
     */
    @PostMapping("/employees")
    public ApiResponse<EmployeeView> createEmployee(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @Valid @RequestBody CreateEmployeeRequest req) {
        return ApiResponse.ok(view(employeeService.createEmployee(tenantId, req.account(), req.name(), req.password(), req.roleId())));
    }

    /** 员工列表分页响应：items 为本页 EmployeeView（不含 passwordHash），total 为同口径总数。 */
    public record EmployeePageView(List<EmployeeView> items, long total, int page, int size) {
    }

    /**
     * 员工列表（分页 + 可选筛选）：keyword 匹配账号/姓名、status 过滤启停；
     * 分页口径与审计日志端点一致（page 0 起、size 1~200，非法回 400 明示）。
     */
    @GetMapping("/employees")
    public ApiResponse<EmployeePageView> listEmployees(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @RequestParam(required = false) String keyword,
                                                       @RequestParam(required = false) Employee.Status status,
                                                       @RequestParam(defaultValue = "0") int page,
                                                       @RequestParam(defaultValue = "50") int size) {
        EmployeeService.EmployeePage result = employeeService.pageEmployees(tenantId, keyword, status, page, size);
        return ApiResponse.ok(new EmployeePageView(
                result.items().stream().map(EmployeeController::view).toList(),
                result.total(), result.page(), result.size()));
    }

    /** 员工详情（数据范围读取面）：三维当前值随详情回读，设置后以此核对。 */
    @GetMapping("/employees/{id}")
    public ApiResponse<EmployeeView> getEmployee(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @PathVariable Long id) {
        return ApiResponse.ok(view(employeeService.getEmployeeById(tenantId, id)));
    }

    /** 员工数据范围设置（TC-WP01-002）：三维分别落值、互不影响，变更写审计（服务层）。 */
    @PostMapping("/employees/{id}/data-scope")
    public ApiResponse<EmployeeView> updateDataScope(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @PathVariable Long id,
                                                     @Valid @RequestBody UpdateDataScopeRequest req) {
        employeeService.updateDataScope(tenantId, id, req.wmsVisibleWarehouseIds(),
                req.ompVisibleWarehouseIds(), req.visibleCustomerIds(), "omp-admin");
        return ApiResponse.ok(view(employeeService.getEmployeeById(tenantId, id)));
    }

    /**
     * 员工启用/禁用（TC-WP01-011 禁用腿）：禁用即时生效——令牌解析逐请求复查员工状态
     * （AuthTokenService 既有口径），被禁用员工的活跃令牌下一次请求即失效。
     */
    @PostMapping("/employees/{id}/status")
    public ApiResponse<EmployeeView> setStatus(@RequestHeader("X-Tenant-Id") Long tenantId,
                                               @PathVariable Long id,
                                               @Valid @RequestBody SetEmployeeStatusRequest req) {
        employeeService.setEmployeeStatus(tenantId, id, req.status(), "omp-admin");
        return ApiResponse.ok(view(employeeService.getEmployeeById(tenantId, id)));
    }

    static EmployeeView view(Employee e) {
        return new EmployeeView(e.getId(), e.getAccount(), e.getName(), e.getStatus().name(), e.getRoleId(),
                e.getWmsVisibleWarehouseIds(), e.getOmpVisibleWarehouseIds(), e.getVisibleCustomerIds());
    }
}
