package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.repo.OmsAccountRepository;
import com.fleexspace.platform.repo.OmsRoleRepository;
import com.fleexspace.platform.repo.PlatformRoleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 会话装配（安全轮·鉴权缺口补齐，frontend/README §16.9 缺口①）：
 * 凭 REST 令牌回当前主体的装配信息——身份、角色与权限节点集、可见仓库/客户清单，
 * 供前端 real 模式以服务端下发替换过渡装配（全量菜单骨架 + 清单留空）。
 *
 * <p>口径：身份与租户一律以令牌解析结果为准（{@link AuthTokenService#resolve}，
 * 解析时已复查主体状态，停用即失效）；权限集按端取（OMP 端回角色的 OMP 权限树节点、
 * WMS 端回 WMS 节点，两棵树不串）；数据范围按规格 §8.2——员工三维各自独立
 * （OMP 可见仓 / WMS 可见仓 / 可见客户，某维为空 = 该维不限制、回租户全量）；
 * OMS 子账号回其客户内角色的菜单权限与账号仓库范围（scopeAll 时回客户可用仓，
 * 否则回账号限定子集），管理员账号无角色（roleName 为空、权限集为空，前端按管理员口径呈现）。
 * 本服务只做装配下发，授权边界仍在服务端各业务端点，不因下发清单放宽任何校验。
 */
@Service
public class SessionAssemblyService {

    public record WarehouseView(Long id, String code, String name) {
    }

    public record CustomerView(Long id, String code, String name) {
    }

    public record EmployeeMeView(String end, String account, String name, Long roleId, String roleName,
                                 List<String> permissions, List<WarehouseView> warehouses,
                                 List<CustomerView> customers) {
    }

    public record OmsCustomerView(Long id, String code, String name, String status) {
    }

    public record OmsMeView(String account, String type, String email, String phone,
                            Long roleId, String roleName, List<String> permissions,
                            OmsCustomerView customer, List<WarehouseView> warehouses) {
    }

    private final AuthTokenService authTokenService;
    private final EmployeeRepository employeeRepository;
    private final PlatformRoleRepository platformRoleRepository;
    private final OmsAccountRepository omsAccountRepository;
    private final OmsRoleRepository omsRoleRepository;
    private final CustomerRepository customerRepository;
    private final WarehouseRepository warehouseRepository;

    public SessionAssemblyService(AuthTokenService authTokenService,
                                  EmployeeRepository employeeRepository,
                                  PlatformRoleRepository platformRoleRepository,
                                  OmsAccountRepository omsAccountRepository,
                                  OmsRoleRepository omsRoleRepository,
                                  CustomerRepository customerRepository,
                                  WarehouseRepository warehouseRepository) {
        this.authTokenService = authTokenService;
        this.employeeRepository = employeeRepository;
        this.platformRoleRepository = platformRoleRepository;
        this.omsAccountRepository = omsAccountRepository;
        this.omsRoleRepository = omsRoleRepository;
        this.customerRepository = customerRepository;
        this.warehouseRepository = warehouseRepository;
    }

    /** 员工装配：end 为请求端（令牌在 OMP/WMS 两端通用，装配按请求端取权限集与可见仓维）。 */
    @Transactional(readOnly = true)
    public EmployeeMeView employeeMe(String rawToken, AuthSession.ClientEnd end) {
        AuthTokenService.AuthPrincipal principal = authTokenService.resolve(rawToken);
        if (principal.principalType() != AuthSession.PrincipalType.EMPLOYEE) {
            throw new BizException(ErrorCode.FORBIDDEN, "令牌主体不是员工");
        }
        Long tenantId = principal.tenantId();
        Employee employee = employeeRepository.findById(principal.principalId())
                .filter(e -> e.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));

        PlatformRole role = null;
        if (employee.getRoleId() != null) {
            role = platformRoleRepository.findById(employee.getRoleId())
                    .filter(r -> r.getTenantId().equals(tenantId))
                    .orElse(null);
        }
        Set<String> permissionSet = role == null
                ? Set.of()
                : (end == AuthSession.ClientEnd.OMP ? role.getOmpPermissions() : role.getWmsPermissions());
        Set<Long> warehouseScope = end == AuthSession.ClientEnd.OMP
                ? employee.getOmpVisibleWarehouseIds()
                : employee.getWmsVisibleWarehouseIds();

        return new EmployeeMeView(end.name(), employee.getAccount(), employee.getName(),
                role == null ? null : role.getId(), role == null ? null : role.getName(),
                sorted(permissionSet),
                resolveWarehouses(tenantId, warehouseScope),
                resolveCustomers(tenantId, employee.getVisibleCustomerIds()));
    }

    /** OMS 账号装配：账号本人信息（F5 口径）+ 所属客户 + 角色菜单权限 + 有效仓库范围。 */
    @Transactional(readOnly = true)
    public OmsMeView omsMe(String rawToken) {
        AuthTokenService.AuthPrincipal principal = authTokenService.resolve(rawToken);
        if (principal.principalType() != AuthSession.PrincipalType.OMS_ACCOUNT) {
            throw new BizException(ErrorCode.FORBIDDEN, "令牌主体不是 OMS 账号");
        }
        Long tenantId = principal.tenantId();
        OmsAccount acc = omsAccountRepository.findById(principal.principalId())
                .filter(a -> a.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
        Customer customer = customerRepository.findByTenantIdAndId(tenantId, acc.getCustomerId())
                .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));

        OmsRole role = null;
        if (acc.getType() == OmsAccount.Type.SUB && acc.getOmsRoleId() != null) {
            role = omsRoleRepository.findById(acc.getOmsRoleId())
                    .filter(r -> r.getTenantId().equals(tenantId) && r.getCustomerId().equals(acc.getCustomerId()))
                    .orElse(null);
        }
        Set<Long> warehouseScope = acc.isWarehouseScopeAll()
                ? customer.getUsableWarehouseIds()
                : acc.getWarehouseIds();

        return new OmsMeView(acc.getAccount(), acc.getType().name(), acc.getEmail(), acc.getPhone(),
                role == null ? null : role.getId(), role == null ? null : role.getName(),
                role == null ? List.of() : sorted(role.getMenuPermissions()),
                new OmsCustomerView(customer.getId(), customer.getCode(), customer.getName(),
                        customer.getStatus().name()),
                resolveWarehouses(tenantId, warehouseScope));
    }

    /** 仓库范围解析：空集 = 不限制（租户全量）；非空 = 仅集合内（不存在/跨租户的 id 静默剔除）。按 id 排序保证下发稳定。 */
    private List<WarehouseView> resolveWarehouses(Long tenantId, Set<Long> scope) {
        List<Warehouse> warehouses;
        if (scope == null || scope.isEmpty()) {
            warehouses = warehouseRepository.findByTenantId(tenantId);
        } else {
            warehouses = new ArrayList<>();
            for (Long id : scope) {
                warehouseRepository.findByTenantIdAndId(tenantId, id).ifPresent(warehouses::add);
            }
        }
        return warehouses.stream()
                .sorted(Comparator.comparing(Warehouse::getId))
                .map(w -> new WarehouseView(w.getId(), w.getCode(), w.getName()))
                .toList();
    }

    /** 客户范围解析：口径同仓库；软删客户从一切清单消失（TC-WP01-012），全量口径取未删集合。 */
    private List<CustomerView> resolveCustomers(Long tenantId, Set<Long> scope) {
        List<Customer> customers;
        if (scope == null || scope.isEmpty()) {
            customers = customerRepository.findByTenantIdAndDeletedFalse(tenantId);
        } else {
            customers = new ArrayList<>();
            for (Long id : scope) {
                customerRepository.findByTenantIdAndId(tenantId, id)
                        .filter(c -> !c.isDeleted())
                        .ifPresent(customers::add);
            }
        }
        return customers.stream()
                .sorted(Comparator.comparing(Customer::getId))
                .map(c -> new CustomerView(c.getId(), c.getCode(), c.getName()))
                .toList();
    }

    private static List<String> sorted(Set<String> nodes) {
        return nodes.stream().sorted().toList();
    }
}
