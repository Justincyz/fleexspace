package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.repo.PlatformRoleRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

/** 员工与平台角色骨架（WP-01）：OMP/WMS 共用账号体系。 */
@Service
public class EmployeeService {

    private final EmployeeRepository employeeRepository;
    private final PlatformRoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;

    public EmployeeService(EmployeeRepository employeeRepository,
                           PlatformRoleRepository roleRepository,
                           PasswordEncoder passwordEncoder,
                           AuditService auditService) {
        this.employeeRepository = employeeRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    @Transactional
    public PlatformRole createRole(Long tenantId, String name,
                                   Set<String> ompPermissions, Set<String> wmsPermissions) {
        if (roleRepository.existsByTenantIdAndName(tenantId, name)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "角色名已存在: " + name);
        }
        PlatformRole role = new PlatformRole();
        role.setTenantId(tenantId);
        role.setName(name);
        if (ompPermissions != null) {
            role.setOmpPermissions(ompPermissions);
        }
        if (wmsPermissions != null) {
            role.setWmsPermissions(wmsPermissions);
        }
        return roleRepository.save(role);
    }

    @Transactional
    public Employee createEmployee(Long tenantId, String account, String name,
                                   String rawPassword, Long roleId) {
        if (employeeRepository.existsByTenantIdAndAccount(tenantId, account)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "员工账号已存在: " + account);
        }
        Employee employee = new Employee();
        employee.setTenantId(tenantId);
        employee.setAccount(account);
        employee.setName(name);
        employee.setPasswordHash(passwordEncoder.encode(rawPassword));
        employee.setRoleId(roleId);
        Employee saved = employeeRepository.save(employee);
        auditService.record(tenantId, "EMPLOYEE", account, "EMPLOYEE_CREATED",
                "Employee", String.valueOf(saved.getId()), null);
        return saved;
    }

    @Transactional
    public void setEmployeeStatus(Long tenantId, Long employeeId, Employee.Status status, String operator) {
        Employee employee = employeeRepository.findById(employeeId)
                .filter(e -> e.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "员工不存在: " + employeeId));
        employee.setStatus(status);
        employeeRepository.save(employee);
        auditService.record(tenantId, "EMPLOYEE", operator, "EMPLOYEE_STATUS_CHANGED",
                "Employee", String.valueOf(employeeId), "status=" + status);
    }

    @Transactional(readOnly = true)
    public Employee getEmployee(Long tenantId, String account) {
        return employeeRepository.findByTenantIdAndAccount(tenantId, account)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "员工不存在: " + account));
    }
}
