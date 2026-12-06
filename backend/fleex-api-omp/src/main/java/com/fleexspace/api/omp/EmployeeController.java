package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.service.EmployeeService;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

/** OMP：员工与平台角色骨架（WP-01）。 */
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

    @PostMapping("/roles")
    public ApiResponse<PlatformRole> createRole(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestBody CreateRoleRequest req) {
        return ApiResponse.ok(employeeService.createRole(tenantId, req.name(), req.ompPermissions(), req.wmsPermissions()));
    }

    @PostMapping("/employees")
    public ApiResponse<Employee> createEmployee(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestBody CreateEmployeeRequest req) {
        return ApiResponse.ok(employeeService.createEmployee(tenantId, req.account(), req.name(), req.password(), req.roleId()));
    }
}
