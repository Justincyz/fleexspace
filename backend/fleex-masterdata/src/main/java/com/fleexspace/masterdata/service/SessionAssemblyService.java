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
import com.fleexspace.platform.permission.MenuCatalog;
import com.fleexspace.platform.permission.PermissionCatalog;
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

    /**
     * 仓库装配视图：timezone 为仓库实体时区原值（D-53-02 后端腿）——
     * 前端 real 装配以此呈现仓库当地时间，此前不下发致前端置空时区、
     * WMS 首页格式化抛错整卡消失。currency 为仓库结算币种原值
     * （D0019 B16①：与时区同批下发，三端呈现同源、不各自查）。
     */
    public record WarehouseView(Long id, String code, String name, String timezone, String currency) {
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

    /** 菜单节点视图（后端权威菜单目录下发）：字段与前端 MenuNode + 对应表逐项同源。 */
    public record MenuNodeView(String code, String title, String path, String placement,
                               boolean locked, String catalogCode, int sortOrder,
                               List<MenuNodeView> children) {
    }

    /** 页内入口键视图：非菜单节点，仅下发其对应目录节点与按当前账号判定的可见性。 */
    public record PageEntryView(String code, String catalogCode, boolean visible) {
    }

    /** 菜单装配视图：end + 按当前账号权限过滤后的菜单树 + 页内入口键可见性。 */
    public record MenuView(String end, List<MenuNodeView> menus, List<PageEntryView> pageEntries) {
    }

    private final AuthTokenService authTokenService;
    private final EmployeeRepository employeeRepository;
    private final PlatformRoleRepository platformRoleRepository;
    private final OmsAccountRepository omsAccountRepository;
    private final OmsRoleRepository omsRoleRepository;
    private final CustomerRepository customerRepository;
    private final WarehouseRepository warehouseRepository;
    private final MenuCatalog menuCatalog;

    public SessionAssemblyService(AuthTokenService authTokenService,
                                  EmployeeRepository employeeRepository,
                                  PlatformRoleRepository platformRoleRepository,
                                  OmsAccountRepository omsAccountRepository,
                                  OmsRoleRepository omsRoleRepository,
                                  CustomerRepository customerRepository,
                                  WarehouseRepository warehouseRepository,
                                  MenuCatalog menuCatalog) {
        this.authTokenService = authTokenService;
        this.employeeRepository = employeeRepository;
        this.platformRoleRepository = platformRoleRepository;
        this.omsAccountRepository = omsAccountRepository;
        this.omsRoleRepository = omsRoleRepository;
        this.customerRepository = customerRepository;
        this.warehouseRepository = warehouseRepository;
        this.menuCatalog = menuCatalog;
    }

    /** 员工装配：end 为请求端（令牌在 OMP/WMS 两端通用，装配按请求端取权限集与可见仓维）。 */
    @Transactional(readOnly = true)
    public EmployeeMeView employeeMe(String rawToken, AuthSession.ClientEnd end) {
        AuthTokenService.AuthPrincipal principal = resolvePrincipal(rawToken, AuthSession.PrincipalType.EMPLOYEE,
                "令牌主体不是员工");
        Long tenantId = principal.tenantId();
        Employee employee = resolveEmployee(tenantId, principal.principalId());
        PlatformRole role = resolveEmployeeRole(tenantId, employee);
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
        AuthTokenService.AuthPrincipal principal = resolvePrincipal(rawToken, AuthSession.PrincipalType.OMS_ACCOUNT,
                "令牌主体不是 OMS 账号");
        Long tenantId = principal.tenantId();
        OmsAccount acc = resolveOmsAccount(tenantId, principal.principalId());
        Customer customer = customerRepository.findByTenantIdAndId(tenantId, acc.getCustomerId())
                .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
        OmsRole role = resolveOmsRole(tenantId, acc);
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

    /**
     * 员工菜单装配（后端权威菜单目录）：凭令牌按请求端取角色权限集（与 {@link #employeeMe}
     * 同一集合），经 {@link MenuCatalog} 过滤后下发菜单树 + 页内入口键可见性，
     * 供前端以服务端下发替换本地菜单目录与对应表（menu-catalog.ts 退役为消费方）。
     * 本装配只收口呈现，授权边界仍在服务端各业务端点（规格 §8.2）。
     */
    @Transactional(readOnly = true)
    public MenuView employeeMenus(String rawToken, AuthSession.ClientEnd end) {
        AuthTokenService.AuthPrincipal principal = resolvePrincipal(rawToken, AuthSession.PrincipalType.EMPLOYEE,
                "令牌主体不是员工");
        Long tenantId = principal.tenantId();
        Employee employee = resolveEmployee(tenantId, principal.principalId());
        PlatformRole role = resolveEmployeeRole(tenantId, employee);
        Set<String> permissionSet = role == null
                ? Set.of()
                : (end == AuthSession.ClientEnd.OMP ? role.getOmpPermissions() : role.getWmsPermissions());
        PermissionCatalog.Tree tree = end == AuthSession.ClientEnd.OMP
                ? PermissionCatalog.Tree.OMP : PermissionCatalog.Tree.WMS;
        return new MenuView(end.name(),
                toNodeViews(menuCatalog.filterMenus(tree, permissionSet)),
                toPageEntryViews(menuCatalog.pageEntryVisibilities(tree, permissionSet)));
    }

    /**
     * OMS 菜单装配：管理员账号无角色、按「管理员直通」口径下发全量菜单（OmsReportController
     * 先例，与前端现行装配一致）；子账号按其客户内角色的菜单权限集过滤（无角色为空集）。
     */
    @Transactional(readOnly = true)
    public MenuView omsMenus(String rawToken) {
        AuthTokenService.AuthPrincipal principal = resolvePrincipal(rawToken, AuthSession.PrincipalType.OMS_ACCOUNT,
                "令牌主体不是 OMS 账号");
        Long tenantId = principal.tenantId();
        OmsAccount acc = resolveOmsAccount(tenantId, principal.principalId());
        PermissionCatalog.Tree tree = PermissionCatalog.Tree.OMS;
        if (acc.getType() == OmsAccount.Type.ADMIN) {
            return new MenuView(tree.name(),
                    toNodeViews(menuCatalog.fullMenus(tree)),
                    toPageEntryViews(menuCatalog.fullPageEntryVisibilities(tree)));
        }
        OmsRole role = resolveOmsRole(tenantId, acc);
        Set<String> permissionSet = role == null ? Set.of() : role.getMenuPermissions();
        return new MenuView(tree.name(),
                toNodeViews(menuCatalog.filterMenus(tree, permissionSet)),
                toPageEntryViews(menuCatalog.pageEntryVisibilities(tree, permissionSet)));
    }

    private List<MenuNodeView> toNodeViews(List<MenuCatalog.FilteredNode> nodes) {
        return nodes.stream().map(filtered -> {
            MenuCatalog.Node n = filtered.node();
            return new MenuNodeView(n.code(), n.title(), n.path(), n.placement(), n.locked(),
                    n.catalogCode(), n.sortOrder(), toNodeViews(filtered.children()));
        }).toList();
    }

    private List<PageEntryView> toPageEntryViews(List<MenuCatalog.PageEntryVisibility> visibilities) {
        return visibilities.stream()
                .map(v -> new PageEntryView(v.entry().code(), v.entry().catalogCode(), v.visible()))
                .toList();
    }

    private AuthTokenService.AuthPrincipal resolvePrincipal(String rawToken,
                                                            AuthSession.PrincipalType expectedType,
                                                            String forbiddenMessage) {
        AuthTokenService.AuthPrincipal principal = authTokenService.resolve(rawToken);
        if (principal.principalType() != expectedType) {
            throw new BizException(ErrorCode.FORBIDDEN, forbiddenMessage);
        }
        return principal;
    }

    private Employee resolveEmployee(Long tenantId, Long employeeId) {
        return employeeRepository.findById(employeeId)
                .filter(e -> e.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
    }

    private PlatformRole resolveEmployeeRole(Long tenantId, Employee employee) {
        if (employee.getRoleId() == null) {
            return null;
        }
        return platformRoleRepository.findById(employee.getRoleId())
                .filter(r -> r.getTenantId().equals(tenantId))
                .orElse(null);
    }

    private OmsAccount resolveOmsAccount(Long tenantId, Long accountId) {
        return omsAccountRepository.findById(accountId)
                .filter(a -> a.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.SESSION_INVALID));
    }

    private OmsRole resolveOmsRole(Long tenantId, OmsAccount acc) {
        if (acc.getType() != OmsAccount.Type.SUB || acc.getOmsRoleId() == null) {
            return null;
        }
        return omsRoleRepository.findById(acc.getOmsRoleId())
                .filter(r -> r.getTenantId().equals(tenantId) && r.getCustomerId().equals(acc.getCustomerId()))
                .orElse(null);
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
                .map(w -> new WarehouseView(w.getId(), w.getCode(), w.getName(), w.getTimezone(),
                        w.getCurrency()))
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
