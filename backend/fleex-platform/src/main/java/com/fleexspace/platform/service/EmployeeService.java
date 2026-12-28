package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.repo.PlatformRoleRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 员工与平台角色（WP-01）：OMP/WMS 共用账号体系。 */
@Service
public class EmployeeService {

    private final EmployeeRepository employeeRepository;
    private final PlatformRoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final PermissionCatalog permissionCatalog;

    public EmployeeService(EmployeeRepository employeeRepository,
                           PlatformRoleRepository roleRepository,
                           PasswordEncoder passwordEncoder,
                           AuditService auditService,
                           PermissionCatalog permissionCatalog) {
        this.employeeRepository = employeeRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.permissionCatalog = permissionCatalog;
    }

    /**
     * 建角色：权限节点按权限树目录级联展开——勾选父级即含全部子孙（TC-WP01-001）；
     * 不在目录中的自由节点名原样保留（骨架兼容）。两棵树分别展开，互不串扰。
     */
    @Transactional
    public PlatformRole createRole(Long tenantId, String name,
                                   Set<String> ompPermissions, Set<String> wmsPermissions) {
        return createRole(tenantId, name, ompPermissions, wmsPermissions, "omp-admin");
    }

    /** 深挖二十三轮：建角色补审计（此前零审计，对比 updateRole/OMS 建角色均有；
     * detail 只记权限计数不落权限集原文）。 */
    @Transactional
    public PlatformRole createRole(Long tenantId, String name,
                                   Set<String> ompPermissions, Set<String> wmsPermissions,
                                   String operator) {
        if (roleRepository.existsByTenantIdAndName(tenantId, name)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "角色名已存在: " + name);
        }
        PlatformRole role = new PlatformRole();
        role.setTenantId(tenantId);
        role.setName(name);
        if (ompPermissions != null) {
            role.setOmpPermissions(permissionCatalog.expandSelection(ompPermissions));
        }
        if (wmsPermissions != null) {
            role.setWmsPermissions(permissionCatalog.expandSelection(wmsPermissions));
        }
        PlatformRole saved = roleRepository.save(role);
        auditService.record(tenantId, "EMPLOYEE", operator, "PLATFORM_ROLE_CREATED",
                "PlatformRole", String.valueOf(saved.getId()),
                "ompPermissionCount=" + saved.getOmpPermissions().size()
                        + ",wmsPermissionCount=" + saved.getWmsPermissions().size());
        return saved;
    }

    /** 平台角色列表（盘点 A20：real 新建员工当场选角色的候选源，id 升序、租户隔离）。 */
    @Transactional(readOnly = true)
    public List<PlatformRole> listRoles(Long tenantId) {
        return roleRepository.findByTenantIdOrderByIdAsc(tenantId);
    }

    /** 平台角色详情（契约缺口三面，frontend §103）：权限集回读供勾选树呈现；他租户按不存在处理。 */
    @Transactional(readOnly = true)
    public PlatformRole getRole(Long tenantId, Long roleId) {
        return roleRepository.findByTenantIdAndId(tenantId, roleId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "角色不存在: " + roleId));
    }

    /**
     * 平台角色更新（契约缺口三面，frontend §103）：name / ompPermissions / wmsPermissions
     * 传 null 表示不改该项，非 null 权限集全量替换并按目录级联展开（与建角色同口径，
     * TC-WP01-001）；改名校验租户内重名（排除自身）。变更写审计，detail 不落权限集原文。
     */
    @Transactional
    public PlatformRole updateRole(Long tenantId, Long roleId, String name,
                                   Set<String> ompPermissions, Set<String> wmsPermissions,
                                   String operator) {
        PlatformRole role = getRole(tenantId, roleId);
        if (name != null) {
            if (name.isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "角色名称不能为空");
            }
            if (!name.equals(role.getName())
                    && roleRepository.existsByTenantIdAndName(tenantId, name)) {
                throw new BizException(ErrorCode.DUPLICATE_CODE, "角色名已存在: " + name);
            }
            role.setName(name);
        }
        if (ompPermissions != null) {
            role.setOmpPermissions(new HashSet<>(permissionCatalog.expandSelection(ompPermissions)));
        }
        if (wmsPermissions != null) {
            role.setWmsPermissions(new HashSet<>(permissionCatalog.expandSelection(wmsPermissions)));
        }
        PlatformRole saved = roleRepository.save(role);
        auditService.record(tenantId, "EMPLOYEE", operator, "PLATFORM_ROLE_UPDATED",
                "PlatformRole", String.valueOf(saved.getId()),
                "ompPermissionCount=" + saved.getOmpPermissions().size()
                        + ",wmsPermissionCount=" + saved.getWmsPermissions().size());
        return saved;
    }

    /** 设置员工数据范围三维（规格 §8.2）：三维分别落值、互不影响，变更写审计。 */
    @Transactional
    public void updateDataScope(Long tenantId, Long employeeId,
                                Set<Long> wmsVisibleWarehouseIds,
                                Set<Long> ompVisibleWarehouseIds,
                                Set<Long> visibleCustomerIds,
                                String operator) {
        Employee employee = employeeRepository.findById(employeeId)
                .filter(e -> e.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "员工不存在: " + employeeId));
        // 防御性拷贝：调用方常传 Set.of 等不可变集合，直接落到实体集合字段会在 merge 时触发
        // Hibernate replaceElements 对不可变集合 clear() 抛 UnsupportedOperationException。
        if (wmsVisibleWarehouseIds != null) {
            employee.setWmsVisibleWarehouseIds(new HashSet<>(wmsVisibleWarehouseIds));
        }
        if (ompVisibleWarehouseIds != null) {
            employee.setOmpVisibleWarehouseIds(new HashSet<>(ompVisibleWarehouseIds));
        }
        if (visibleCustomerIds != null) {
            employee.setVisibleCustomerIds(new HashSet<>(visibleCustomerIds));
        }
        employeeRepository.save(employee);
        auditService.record(tenantId, "EMPLOYEE", operator, "EMPLOYEE_DATA_SCOPE_CHANGED",
                "Employee", String.valueOf(employeeId), null);
    }

    @Transactional
    public Employee createEmployee(Long tenantId, String account, String name,
                                   String rawPassword, Long roleId) {
        return createEmployee(tenantId, account, name, rawPassword, roleId, null);
    }

    /**
     * 建员工（P0011 上级可选）：superiorEmployeeId 非空时须同租户启用员工
     * （新员工尚无下属，防环在维护面校验）；未传 = 未设上级，列表「未设上级」
     * 筛选承接补设，不推断回填。
     */
    @Transactional
    public Employee createEmployee(Long tenantId, String account, String name,
                                   String rawPassword, Long roleId, Long superiorEmployeeId) {
        return createEmployee(tenantId, account, name, rawPassword, roleId,
                superiorEmployeeId, "omp-admin");
    }

    /** 深挖二十三轮：EMPLOYEE_CREATED actor 此前写新员工自己账号，谁建的查不到；
     * 现记创建者，detail 补 account/roleId（非秘密）。 */
    @Transactional
    public Employee createEmployee(Long tenantId, String account, String name,
                                   String rawPassword, Long roleId, Long superiorEmployeeId,
                                   String operator) {
        if (employeeRepository.existsByTenantIdAndAccount(tenantId, account)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "员工账号已存在: " + account);
        }
        // 深挖四十五轮（§149 员工角色范围悬空引用销项）：roleId 此前不校验，
        // 不存在/他租户角色落库后权限装配无落点（菜单空转、串权隐患）。
        // 非空角色须同租户真实存在（同上级员工口径）；未绑角色维持可空。
        if (roleId != null) {
            getRole(tenantId, roleId);
        }
        if (superiorEmployeeId != null) {
            Employee superior = employeeRepository.findByTenantIdAndId(tenantId, superiorEmployeeId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "上级员工不存在: " + superiorEmployeeId));
            if (superior.getStatus() != Employee.Status.ENABLED) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "上级员工已停用，不可指派: " + superior.getAccount());
            }
        }
        Employee employee = new Employee();
        employee.setTenantId(tenantId);
        employee.setAccount(account);
        employee.setName(name);
        employee.setPasswordHash(passwordEncoder.encode(rawPassword));
        employee.setRoleId(roleId);
        employee.setSuperiorEmployeeId(superiorEmployeeId);
        Employee saved = employeeRepository.save(employee);
        auditService.record(tenantId, "EMPLOYEE", operator, "EMPLOYEE_CREATED",
                "Employee", String.valueOf(saved.getId()),
                "account=" + account + ",roleId=" + roleId
                        + (superiorEmployeeId == null ? ""
                        : ",superiorEmployeeId=" + superiorEmployeeId));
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

    /** 员工列表分页响应（OMP 列表面）：items 为本页员工（id 升序，创建先后），total 为同口径总数。 */
    public record EmployeePage(List<Employee> items, long total, int page, int size) {
    }

    /**
     * 员工列表只读查询（OMP 员工列表端点，契约 OMP v1.0.15）：按租户隔离；
     * keyword（账号或姓名包含匹配，大小写不敏感）与 status（启停状态）均为可选筛选
     * （null/空白不过滤）；page 0 起、size 1~200，参数非法直接拒绝不静默钳制
     * （与审计日志分页同口径，AuditService.pageLogs 先例）。
     */
    @Transactional(readOnly = true)
    public EmployeePage pageEmployees(Long tenantId, String keyword, Employee.Status status, int page, int size) {
        return pageEmployees(tenantId, keyword, status, false, null, page, size);
    }

    /**
     * 员工列表分页（P0011 筛选扩展）：withoutSuperior = 仅未设上级；
     * superiorEmployeeId = 仅该员工直属下属；与 keyword/status 可组合。
     */
    @Transactional(readOnly = true)
    public EmployeePage pageEmployees(Long tenantId, String keyword, Employee.Status status,
                                      boolean withoutSuperior, Long superiorEmployeeId,
                                      int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        String kw = (keyword == null || keyword.isBlank()) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        Specification<Employee> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (kw != null) {
                String pattern = "%" + escapeLike(kw) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("account")), pattern, '\\'),
                        cb.like(cb.lower(root.get("name")), pattern, '\\')));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (withoutSuperior) {
                predicates.add(cb.isNull(root.get("superiorEmployeeId")));
            }
            if (superiorEmployeeId != null) {
                predicates.add(cb.equal(root.get("superiorEmployeeId"), superiorEmployeeId));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<Employee> result = employeeRepository.findAll(spec,
                PageRequest.of(page, size, Sort.by("id").ascending()));
        return new EmployeePage(result.getContent(), result.getTotalElements(), page, size);
    }

    /** 按 id 取员工（管理面以 id 寻址）：不存在或跨租户一律 NOT_FOUND，不泄露他租户存在性。 */
    @Transactional(readOnly = true)
    public Employee getEmployeeById(Long tenantId, Long employeeId) {
        return employeeRepository.findById(employeeId)
                .filter(e -> e.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "员工不存在: " + employeeId));
    }

    /** LIKE 通配符转义（深挖 §118，同 AuditService 口径）：%/_/\ 按字面匹配。 */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
