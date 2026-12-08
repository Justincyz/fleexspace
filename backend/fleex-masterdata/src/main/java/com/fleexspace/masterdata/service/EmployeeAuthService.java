package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.repo.PlatformRoleRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 员工登录（OMP/WMS 同一员工账号体系，安全轮 2026-12-07）：
 * 校验顺序与 OMS 口径一致——账号不存在或密码错误 → AUTH_FAILED（不区分，避免账号枚举）；
 * 密码通过后判停用 → ACCOUNT_DISABLED；再按端校验角色权限——角色须在该端权限树
 * 至少持有一个节点，否则 FORBIDDEN（无角色同样按无权限处理）。通过后签发令牌（末端签发，
 * 鉴权本体见 {@link AuthTokenService}）。
 */
@Service
public class EmployeeAuthService {

    private final EmployeeRepository employeeRepository;
    private final PlatformRoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthTokenService authTokenService;

    public EmployeeAuthService(EmployeeRepository employeeRepository,
                               PlatformRoleRepository roleRepository,
                               PasswordEncoder passwordEncoder,
                               AuthTokenService authTokenService) {
        this.employeeRepository = employeeRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.authTokenService = authTokenService;
    }

    @Transactional
    public AuthTokenService.IssuedToken login(Long tenantId, String account, String rawPassword,
                                              AuthSession.ClientEnd end, String deviceId) {
        Employee employee = employeeRepository.findByTenantIdAndAccount(tenantId, account)
                .orElseThrow(() -> new BizException(ErrorCode.AUTH_FAILED));
        if (!passwordEncoder.matches(rawPassword, employee.getPasswordHash())) {
            throw new BizException(ErrorCode.AUTH_FAILED);
        }
        if (employee.getStatus() == Employee.Status.DISABLED) {
            throw new BizException(ErrorCode.ACCOUNT_DISABLED);
        }
        assertEndPermission(tenantId, employee, end);
        return authTokenService.issueForEmployee(tenantId, employee, end, deviceId);
    }

    private void assertEndPermission(Long tenantId, Employee employee, AuthSession.ClientEnd end) {
        boolean allowed = false;
        if (employee.getRoleId() != null) {
            PlatformRole role = roleRepository.findById(employee.getRoleId())
                    .filter(r -> r.getTenantId().equals(tenantId))
                    .orElse(null);
            if (role != null) {
                allowed = end == AuthSession.ClientEnd.OMP
                        ? !role.getOmpPermissions().isEmpty()
                        : !role.getWmsPermissions().isEmpty();
            }
        }
        if (!allowed) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "当前账号角色无" + end.name() + "端权限");
        }
    }
}
