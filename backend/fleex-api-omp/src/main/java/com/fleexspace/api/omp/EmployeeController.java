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
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

/**
 * OMP：员工与平台角色（WP-01）。
 * OMS 账号/角色管理 REST 面补齐包（契约 OMP v1.0.12）续增员工管理面三腿——
 * QA 自动化 B8 缺口②同簇：员工数据范围（TC-WP01-002）与员工禁用（TC-WP01-011）
 * 此前只有服务层（EmployeeService.updateDataScope / setEmployeeStatus）。
 * 员工视图不回 passwordHash（哈希永不出服务端）。
 */
@RestController
@RequestMapping("/api/omp")
public class EmployeeController {

    private final EmployeeService employeeService;

    public EmployeeController(EmployeeService employeeService) {
        this.employeeService = employeeService;
    }

    public record CreateRoleRequest(@NotBlank String name, Set<String> ompPermissions, Set<String> wmsPermissions) {
    }

    public record CreateEmployeeRequest(@NotBlank String account, @NotBlank String name,
                                        @NotBlank String password, Long roleId) {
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

    public record SetEmployeeStatusRequest(@NotNull Employee.Status status) {
    }

    @PostMapping("/roles")
    public ApiResponse<PlatformRole> createRole(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @Valid @RequestBody CreateRoleRequest req) {
        return ApiResponse.ok(employeeService.createRole(tenantId, req.name(), req.ompPermissions(), req.wmsPermissions()));
    }

    @PostMapping("/employees")
    public ApiResponse<Employee> createEmployee(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @Valid @RequestBody CreateEmployeeRequest req) {
        return ApiResponse.ok(employeeService.createEmployee(tenantId, req.account(), req.name(), req.password(), req.roleId()));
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
