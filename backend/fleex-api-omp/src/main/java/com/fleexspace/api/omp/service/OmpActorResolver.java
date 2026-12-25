package com.fleexspace.api.omp.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.repo.PlatformRoleRepository;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * OMP 操作者解析（与 EmployeeController.actor 同口径，抽为共用组件供
 * 后续 OMP 面复用）：Bearer 令牌 → 员工 + 角色 OMP 权限集；无令牌 →
 * 过渡期系统管理员（legacy 模式由过滤器放行，权限全通）。
 *
 * <p>深挖二十五轮：OMP 全部写面 operator 硬编码（内联 omp-admin 与公告/
 * 预警规则/汇率常量 omp-operator 共 70 处）统一改经本解析器取账号落痕，
 * legacy 无令牌统一回落 omp-admin；不新增 covers() 权限门。</p>
 */
@Component
public class OmpActorResolver {

    /** 操作者身份：systemAdmin = 过渡期无令牌口径。 */
    public record Actor(Long employeeId, String account, boolean systemAdmin, Set<String> ompPermissions) {

        public static Actor system() {
            return new Actor(null, "omp-admin", true, Set.of());
        }

        /** 权限覆盖判定：系统管理员全通；祖先勾选覆盖子孙（兼容未展开的存量集合）。 */
        public boolean covers(String code) {
            if (systemAdmin) {
                return true;
            }
            Set<String> perms = ompPermissions == null ? Set.of() : ompPermissions;
            if (perms.contains(code)) {
                return true;
            }
            String prefix = code;
            int dot;
            while ((dot = prefix.lastIndexOf('.')) > 0) {
                prefix = prefix.substring(0, dot);
                if (perms.contains(prefix)) {
                    return true;
                }
            }
            return false;
        }

        public void require(boolean allowed, String message) {
            if (!allowed) {
                throw new BizException(ErrorCode.FORBIDDEN, message);
            }
        }
    }

    private final AuthTokenService authTokenService;
    private final EmployeeRepository employeeRepository;
    private final PlatformRoleRepository roleRepository;

    public OmpActorResolver(AuthTokenService authTokenService,
                            EmployeeRepository employeeRepository,
                            PlatformRoleRepository roleRepository) {
        this.authTokenService = authTokenService;
        this.employeeRepository = employeeRepository;
        this.roleRepository = roleRepository;
    }

    public Actor resolve(Long tenantId, String authorization) {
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
                return new Actor(employee.getId(), employee.getAccount(), false, permissions);
            }
        }
        return Actor.system();
    }
}
