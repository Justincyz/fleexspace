package com.fleexspace.api.omp.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.EmployeeCustomerBinding;
import com.fleexspace.platform.domain.EmployeeCustomerBindingChange;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.domain.ResponsibilityVacuumTodo;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.repo.EmployeeCustomerBindingChangeRepository;
import com.fleexspace.platform.repo.EmployeeCustomerBindingRepository;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.repo.PlatformRoleRepository;
import com.fleexspace.platform.repo.ResponsibilityVacuumTodoRepository;
import com.fleexspace.platform.repo.TenantRepository;
import com.fleexspace.platform.service.AuditService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 员工责任编排（P0011 / D0013 / 规格 §8.4，契约 OMP v1.0.23）。
 *
 * <p>落点说明：绑定/变更/真空待办实体在 fleex-platform（只存 id），但停用预览
 * 须装配客户、仓库与十余类在途单据并按三维数据范围判定——platform 依赖图上
 * 够不到 masterdata/inbound/outbound/billing。本服务置于 fleex-api-omp 编排层
 * （该模块本就依赖全部领域模块），不把员工责任塞进 billing 领域。</p>
 *
 * <p>口径要点：责任 = 员工-客户绑定；停用先预览后确认，确认在单事务内以最新
 * 数据复检（预览不作执行凭证，防并发绕过）；拦截时不转交、不变更状态；
 * 唯一可见人三维逐维（空集合 = 全部可达、只数启用员工），客户维命中随绑定
 * 转交且目标可达而解除、仓库维恒拦；紧急停用仅最高管理员、仍转交、真空落
 * 待办队列。最高管理员落地口径：过渡期无令牌系统管理员，或令牌员工同时具
 * 账号编辑（OMP-4.1.2）与角色编辑（OMP-4.2.2）权限——现有模型无独立
 * 「最高管理员」字段，不新造产品字段。</p>
 */
@Service
public class EmployeeResponsibilityService {

    /** 操作者身份：systemAdmin = 过渡期无令牌口径（legacy 模式下由过滤器放行）。 */
    public record Actor(Long employeeId, String account, boolean systemAdmin, Set<String> ompPermissions) {
        public static Actor system() {
            return new Actor(null, "omp-admin", true, Set.of());
        }
    }

    public record EmployeeView(Long id, String account, String name, String status, Long roleId,
                               Set<Long> wmsVisibleWarehouseIds, Set<Long> ompVisibleWarehouseIds,
                               Set<Long> visibleCustomerIds, Long superiorEmployeeId,
                               String superiorAccount, String superiorName,
                               long boundCustomerCount, long directSubordinateCount,
                               boolean fallbackAdministrator) {
    }

    public record ResponsibilityFallbackView(Long employeeId, String account, String name) {
    }

    public record CustomerResponsibleEmployeeView(Long customerId, String customerCode, String customerName,
                                                  String customerStatus, Long employeeId,
                                                  String employeeAccount, String employeeName,
                                                  List<String> warnings) {
    }

    /** 绑定清单分页响应（盘点 A7）：items 为本页行（客户 id 升序），total 为同筛选口径总数。 */
    public record BindingPage(List<CustomerResponsibleEmployeeView> items,
                              long total, int page, int size) {
    }

    public record TransferTarget(Long employeeId, String account, String name,
                                 String resolution, String explanation) {
    }

    public record TransferCustomer(Long customerId, String customerCode, String customerName,
                                   String customerStatus, long inFlightDocumentCount,
                                   boolean reachable, List<String> unreachableReasons) {
    }

    public record Interception(String dimension, Long objectId, String objectCode,
                               String objectName, String message) {
    }

    public record Blocker(String code, String message, String dimension, Long objectId) {
    }

    public record DisablePreview(Long employeeId, String account, String name, String status,
                                 boolean alreadyDisabled, long boundCustomerCount,
                                 long inFlightDocumentCount, long directSubordinateCount,
                                 boolean fallbackAdministrator, Long fallbackAdministratorId,
                                 TransferTarget transferTarget,
                                 List<TransferCustomer> transferCustomers,
                                 List<Interception> interceptions,
                                 List<Blocker> blockers, List<String> warnings,
                                 boolean canDisable) {
    }

    public record DisableResult(Long employeeId, String status, boolean alreadyDisabled,
                                boolean emergency, String transferBatchNo,
                                long transferredCustomerCount, long inFlightDocumentCount,
                                Long transferTargetEmployeeId, Long fallbackAdministratorId,
                                long vacuumTodoCount) {
    }

    public record VacuumTodoView(Long id, Long employeeId, String employeeAccount,
                                 Long customerId, Long warehouseId, String dimension,
                                 String reason, String status, String resolvedBy,
                                 Instant resolvedAt, Instant createdAt) {
    }

    private record WarehouseReach(String dimension, Long warehouseId, String docType) {
    }

    private static final class InFlight {
        long count;
        final Set<WarehouseReach> reaches = new LinkedHashSet<>();
    }

    private record PreviewData(Employee employee, Map<Long, Employee> employees,
                               List<EmployeeCustomerBinding> bindings,
                               Map<Long, Customer> boundCustomers,
                               Map<Long, InFlight> inFlight,
                               Employee target, String targetResolution, String targetExplanation,
                               Long currentFallbackId, Long effectiveFallbackId,
                               List<TransferCustomer> transferCustomers,
                               List<Interception> interceptions,
                               List<Blocker> blockers, List<String> warnings,
                               long directSubordinateCount) {
        long inFlightTotal() {
            return inFlight.values().stream().mapToLong(v -> v.count).sum();
        }
    }

    private final EmployeeRepository employeeRepository;
    private final PlatformRoleRepository roleRepository;
    private final TenantRepository tenantRepository;
    private final EmployeeCustomerBindingRepository bindingRepository;
    private final EmployeeCustomerBindingChangeRepository changeRepository;
    private final ResponsibilityVacuumTodoRepository todoRepository;
    private final CustomerRepository customerRepository;
    private final WarehouseRepository warehouseRepository;
    private final AuditService auditService;

    @PersistenceContext
    private EntityManager entityManager;

    public EmployeeResponsibilityService(EmployeeRepository employeeRepository,
                                         PlatformRoleRepository roleRepository,
                                         TenantRepository tenantRepository,
                                         EmployeeCustomerBindingRepository bindingRepository,
                                         EmployeeCustomerBindingChangeRepository changeRepository,
                                         ResponsibilityVacuumTodoRepository todoRepository,
                                         CustomerRepository customerRepository,
                                         WarehouseRepository warehouseRepository,
                                         AuditService auditService) {
        this.employeeRepository = employeeRepository;
        this.roleRepository = roleRepository;
        this.tenantRepository = tenantRepository;
        this.bindingRepository = bindingRepository;
        this.changeRepository = changeRepository;
        this.todoRepository = todoRepository;
        this.customerRepository = customerRepository;
        this.warehouseRepository = warehouseRepository;
        this.auditService = auditService;
    }

    // ---------------------------------------------------------------- 权限

    private boolean covers(Actor actor, String code) {
        if (actor.systemAdmin()) {
            return true;
        }
        Set<String> perms = actor.ompPermissions() == null ? Set.of() : actor.ompPermissions();
        if (perms.contains(code)) {
            return true;
        }
        // 祖先勾选（角色创建时已级联展开，此处兼容未展开的存量集合）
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

    private boolean isEmployeeAdmin(Actor actor) {
        return covers(actor, "OMP-4.1.2");
    }

    private boolean canDisable(Actor actor) {
        return isEmployeeAdmin(actor) || covers(actor, "OMP-4.1.7");
    }

    private boolean canPreview(Actor actor) {
        return canDisable(actor) || covers(actor, "OMP-4.1.8") || covers(actor, "OMP-4.1.3");
    }

    private boolean isCustomerAdmin(Actor actor) {
        return covers(actor, "OMP-1.1.22") || covers(actor, "OMP-1.1.2");
    }

    private boolean isHighestAdmin(Actor actor) {
        return actor.systemAdmin()
                || (covers(actor, "OMP-4.1.2") && covers(actor, "OMP-4.2.2"));
    }

    private void require(boolean allowed, String message) {
        if (!allowed) {
            throw new BizException(ErrorCode.FORBIDDEN, message);
        }
    }

    // ---------------------------------------------------------------- 员工视图

    @Transactional(readOnly = true)
    public EmployeeView employeeView(Long tenantId, Employee employee) {
        return employeeViews(tenantId, List.of(employee)).get(0);
    }

    @Transactional(readOnly = true)
    public List<EmployeeView> employeeViews(Long tenantId, List<Employee> employees) {
        if (employees.isEmpty()) {
            return List.of();
        }
        List<Employee> all = employeeRepository.findByTenantId(tenantId);
        Map<Long, Employee> byId = all.stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity(), (a, b) -> a));
        Map<Long, Long> subordinateCounts = all.stream()
                .filter(e -> e.getSuperiorEmployeeId() != null)
                .collect(Collectors.groupingBy(Employee::getSuperiorEmployeeId, Collectors.counting()));
        Set<Long> ids = employees.stream().map(Employee::getId).collect(Collectors.toSet());
        Map<Long, Long> boundCounts = bindingRepository
                .findByTenantIdAndEmployeeIdIn(tenantId, ids).stream()
                .collect(Collectors.groupingBy(EmployeeCustomerBinding::getEmployeeId, Collectors.counting()));
        Long fallbackId = tenantRepository.findById(tenantId)
                .map(Tenant::getResponsibilityFallbackEmployeeId).orElse(null);
        return employees.stream().map(e -> {
            Employee superior = e.getSuperiorEmployeeId() == null ? null : byId.get(e.getSuperiorEmployeeId());
            return new EmployeeView(e.getId(), e.getAccount(), e.getName(), e.getStatus().name(),
                    e.getRoleId(), e.getWmsVisibleWarehouseIds(), e.getOmpVisibleWarehouseIds(),
                    e.getVisibleCustomerIds(), e.getSuperiorEmployeeId(),
                    superior == null ? null : superior.getAccount(),
                    superior == null ? null : superior.getName(),
                    boundCounts.getOrDefault(e.getId(), 0L),
                    subordinateCounts.getOrDefault(e.getId(), 0L),
                    e.getId().equals(fallbackId));
        }).toList();
    }

    // ---------------------------------------------------------------- 上级 / 兜底

    @Transactional
    public EmployeeView setSuperior(Long tenantId, Long employeeId, Long superiorEmployeeId, Actor actor) {
        require(isEmployeeAdmin(actor), "无员工管理权限，不可维护员工上级");
        Employee employee = requireEmployee(tenantId, employeeId);
        if (Objects.equals(employee.getSuperiorEmployeeId(), superiorEmployeeId)) {
            return employeeView(tenantId, employee);
        }
        if (superiorEmployeeId != null) {
            if (superiorEmployeeId.equals(employeeId)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "员工不可将自己设为上级");
            }
            Employee superior = requireEmployee(tenantId, superiorEmployeeId);
            if (superior.getStatus() != Employee.Status.ENABLED) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "上级员工已停用，不可指派: " + superior.getAccount());
            }
            // 防环：自拟任上级沿上级链上溯，命中本人即拟任者为本人下属
            Set<Long> seen = new HashSet<>();
            Long cursor = superior.getSuperiorEmployeeId();
            while (cursor != null && seen.add(cursor)) {
                if (cursor.equals(employeeId)) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "不可将下属设为上级（上级关系成环）: " + superior.getAccount());
                }
                Employee next = employeeRepository.findByTenantIdAndId(tenantId, cursor).orElse(null);
                cursor = next == null ? null : next.getSuperiorEmployeeId();
            }
        }
        Long old = employee.getSuperiorEmployeeId();
        employee.setSuperiorEmployeeId(superiorEmployeeId);
        employee.setUpdatedBy(actor.account());
        employeeRepository.save(employee);
        audit(tenantId, actor, "EMPLOYEE_SUPERIOR_CHANGED", "Employee", employeeId,
                "from=" + old + ",to=" + superiorEmployeeId);
        return employeeView(tenantId, employee);
    }

    @Transactional(readOnly = true)
    public ResponsibilityFallbackView getFallback(Long tenantId) {
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "租户不存在: " + tenantId));
        return fallbackView(tenantId, tenant.getResponsibilityFallbackEmployeeId());
    }

    @Transactional
    public ResponsibilityFallbackView setFallback(Long tenantId, Long employeeId, Actor actor) {
        require(isEmployeeAdmin(actor), "无员工管理权限，不可指定兜底责任管理员");
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "租户不存在: " + tenantId));
        Employee target = requireEnabledEmployee(tenantId, employeeId, "兜底责任管理员");
        if (employeeId.equals(tenant.getResponsibilityFallbackEmployeeId())) {
            return fallbackView(tenantId, employeeId);
        }
        Long old = tenant.getResponsibilityFallbackEmployeeId();
        tenant.setResponsibilityFallbackEmployeeId(employeeId);
        tenantRepository.save(tenant);
        audit(tenantId, actor, "RESPONSIBILITY_FALLBACK_CHANGED", "Tenant", tenantId,
                "from=" + old + ",to=" + employeeId + ",account=" + target.getAccount());
        return fallbackView(tenantId, employeeId);
    }

    private ResponsibilityFallbackView fallbackView(Long tenantId, Long employeeId) {
        if (employeeId == null) {
            return new ResponsibilityFallbackView(null, null, null);
        }
        Employee e = employeeRepository.findByTenantIdAndId(tenantId, employeeId).orElse(null);
        return new ResponsibilityFallbackView(employeeId,
                e == null ? null : e.getAccount(), e == null ? null : e.getName());
    }

    // ---------------------------------------------------------------- 客户绑定

    @Transactional(readOnly = true)
    public CustomerResponsibleEmployeeView getCustomerBinding(Long tenantId, Long customerId) {
        Customer customer = requireCustomer(tenantId, customerId);
        EmployeeCustomerBinding binding = bindingRepository
                .findByTenantIdAndCustomerId(tenantId, customerId).orElse(null);
        return bindingView(tenantId, customer, binding);
    }

    /**
     * 绑定清单服务端分页（盘点 A7，契约 OMP v1.0.33）：宇宙 = 未软删客户
     * （未绑定显式成行），employeeId 筛某员工名下、unboundOnly 筛未绑定，
     * 两者互斥；分页下推数据库（客户 id 升序），本页行批量装配——绑定行、
     * 负责员工、仓库目录各一次查询，不再逐行查询。page 0 起、size 1~200，
     * 参数非法直接拒绝不静默钳制（与员工列表分页同口径）。
     */
    @Transactional(readOnly = true)
    public BindingPage pageBindings(Long tenantId, Long employeeId, boolean unboundOnly,
                                    int page, int size) {
        if (employeeId != null && unboundOnly) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "employeeId 与 unboundOnly 不可同时筛选");
        }
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        PageRequest pageable = PageRequest.of(page, size, Sort.by("id").ascending());
        Page<Customer> result;
        if (employeeId != null) {
            List<Long> customerIds = bindingRepository
                    .findByTenantIdAndEmployeeIdOrderByCustomerIdAsc(tenantId, employeeId)
                    .stream().map(EmployeeCustomerBinding::getCustomerId).toList();
            result = customerIds.isEmpty()
                    ? Page.empty(pageable)
                    : customerRepository.findByTenantIdAndDeletedFalseAndIdIn(
                            tenantId, customerIds, pageable);
        } else if (unboundOnly) {
            List<Long> boundIds = bindingRepository.findBoundCustomerIdsByTenantId(tenantId);
            result = boundIds.isEmpty()
                    ? customerRepository.findByTenantIdAndDeletedFalse(tenantId, pageable)
                    : customerRepository.findByTenantIdAndDeletedFalseAndIdNotIn(
                            tenantId, boundIds, pageable);
        } else {
            result = customerRepository.findByTenantIdAndDeletedFalse(tenantId, pageable);
        }
        return new BindingPage(bindingViews(tenantId, result.getContent()),
                result.getTotalElements(), page, size);
    }

    /**
     * 员工候选集（盘点 A8，契约 OMP v1.0.33）：选择器候选专用全量读面，
     * 不分页、不受员工列表 size=200 上限截断（员工超 200 时候选仍完整）；
     * keyword（账号或姓名包含匹配，大小写不敏感）与 status 均为可选收窄，
     * 缺省全状态（停用员工是否可选由选择器按场景过滤，服务端不预删）；
     * id 升序，视图与员工列表同形（含上级/数据范围/绑定计数，不含
     * passwordHash）。
     */
    @Transactional(readOnly = true)
    public List<EmployeeView> employeeCandidates(Long tenantId, String keyword,
                                                 Employee.Status status) {
        String kw = (keyword == null || keyword.isBlank())
                ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<Employee> candidates = employeeRepository.findByTenantId(tenantId).stream()
                .sorted(Comparator.comparing(Employee::getId))
                .filter(e -> status == null || e.getStatus() == status)
                .filter(e -> kw == null
                        || e.getAccount().toLowerCase(Locale.ROOT).contains(kw)
                        || e.getName().toLowerCase(Locale.ROOT).contains(kw))
                .toList();
        return employeeViews(tenantId, candidates);
    }

    /**
     * 绑/改绑/解绑（P0011 权限）：管理员任意维护；直属上级可改绑/解绑直属
     * 下属名下客户；负责员工本人不得自解绑。目标须启用且可见客户维可达，
     * 可用仓不可见只警告不拦。
     */
    @Transactional
    public CustomerResponsibleEmployeeView setCustomerBinding(Long tenantId, Long customerId,
                                                              Long employeeId, Actor actor) {
        Customer customer = requireCustomer(tenantId, customerId);
        EmployeeCustomerBinding current = bindingRepository
                .findByTenantIdAndCustomerId(tenantId, customerId).orElse(null);
        Long currentEmployeeId = current == null ? null : current.getEmployeeId();
        boolean admin = isCustomerAdmin(actor);
        boolean superiorOfCurrent = false;
        if (currentEmployeeId != null && actor.employeeId() != null) {
            Employee currentEmployee = employeeRepository
                    .findByTenantIdAndId(tenantId, currentEmployeeId).orElse(null);
            superiorOfCurrent = currentEmployee != null
                    && actor.employeeId().equals(currentEmployee.getSuperiorEmployeeId());
        }
        if (employeeId == null && actor.employeeId() != null
                && actor.employeeId().equals(currentEmployeeId)) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "负责员工本人不可自解绑，请联系管理员或直属上级");
        }
        if (Objects.equals(currentEmployeeId, employeeId)) {
            // 幂等无变更：管理员/直属上级/本人（同值确认）可达，其余拒绝
            require(admin || superiorOfCurrent
                            || (actor.employeeId() != null && actor.employeeId().equals(currentEmployeeId)),
                    "无客户负责员工维护权限");
            return bindingView(tenantId, customer, current);
        }
        require(admin || superiorOfCurrent, "无客户负责员工维护权限");

        Employee target = null;
        if (employeeId != null) {
            target = requireEnabledEmployee(tenantId, employeeId, "负责员工");
            if (!canAccessCustomer(target, customerId)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "负责员工数据范围看不见该客户，不可绑定: " + target.getAccount());
            }
        }

        EmployeeCustomerBindingChange.Trigger trigger;
        if (current == null) {
            trigger = EmployeeCustomerBindingChange.Trigger.MANUAL_BIND;
            EmployeeCustomerBinding binding = new EmployeeCustomerBinding();
            binding.setTenantId(tenantId);
            binding.setCustomerId(customerId);
            binding.setEmployeeId(employeeId);
            binding.setCreatedBy(actor.account());
            binding.setUpdatedBy(actor.account());
            try {
                current = bindingRepository.saveAndFlush(binding);
            } catch (DataIntegrityViolationException ex) {
                // 唯一约束撞库残窗翻译（与 GlobalExceptionHandler 同文案）
                throw new BizException(ErrorCode.DUPLICATE_CODE, "该客户已绑定负责员工，请刷新后重试");
            }
        } else if (employeeId == null) {
            trigger = EmployeeCustomerBindingChange.Trigger.MANUAL_UNBIND;
            bindingRepository.delete(current);
            bindingRepository.flush();
            current = null;
        } else {
            trigger = EmployeeCustomerBindingChange.Trigger.MANUAL_REBIND;
            current.setEmployeeId(employeeId);
            current.setUpdatedBy(actor.account());
            current = bindingRepository.saveAndFlush(current);
        }
        recordChange(tenantId, customerId, currentEmployeeId, employeeId, trigger, null, actor);
        audit(tenantId, actor, "CUSTOMER_RESPONSIBLE_EMPLOYEE_CHANGED", "Customer", customerId,
                "from=" + currentEmployeeId + ",to=" + employeeId + ",trigger=" + trigger);
        return bindingView(tenantId, customer, current);
    }

    private CustomerResponsibleEmployeeView bindingView(Long tenantId, Customer customer,
                                                        EmployeeCustomerBinding binding) {
        Employee employee = binding == null ? null : employeeRepository
                .findByTenantIdAndId(tenantId, binding.getEmployeeId()).orElse(null);
        Map<Long, Warehouse> warehouses = employee == null ? Map.of()
                : warehouseRepository.findByTenantId(tenantId).stream()
                        .collect(Collectors.toMap(Warehouse::getId, Function.identity(), (a, b) -> a));
        return bindingView(customer, binding, employee, warehouses);
    }

    /** 本页批量装配（盘点 A7）：绑定行/负责员工/仓库目录各一次查询。 */
    private List<CustomerResponsibleEmployeeView> bindingViews(Long tenantId,
                                                               List<Customer> customers) {
        if (customers.isEmpty()) {
            return List.of();
        }
        List<Long> customerIds = customers.stream().map(Customer::getId).toList();
        Map<Long, EmployeeCustomerBinding> byCustomer = bindingRepository
                .findByTenantIdAndCustomerIdIn(tenantId, customerIds).stream()
                .collect(Collectors.toMap(EmployeeCustomerBinding::getCustomerId,
                        Function.identity(), (a, b) -> a));
        Set<Long> employeeIds = byCustomer.values().stream()
                .map(EmployeeCustomerBinding::getEmployeeId).collect(Collectors.toSet());
        Map<Long, Employee> employeesById = employeeIds.isEmpty() ? Map.of()
                : employeeRepository.findAllById(employeeIds).stream()
                        .filter(e -> tenantId.equals(e.getTenantId()))
                        .collect(Collectors.toMap(Employee::getId, Function.identity(), (a, b) -> a));
        Map<Long, Warehouse> warehouses = employeeIds.isEmpty() ? Map.of()
                : warehouseRepository.findByTenantId(tenantId).stream()
                        .collect(Collectors.toMap(Warehouse::getId, Function.identity(), (a, b) -> a));
        return customers.stream().map(c -> {
            EmployeeCustomerBinding binding = byCustomer.get(c.getId());
            Employee employee = binding == null ? null : employeesById.get(binding.getEmployeeId());
            return bindingView(c, binding, employee, warehouses);
        }).toList();
    }

    private CustomerResponsibleEmployeeView bindingView(Customer customer,
                                                        EmployeeCustomerBinding binding,
                                                        Employee employee,
                                                        Map<Long, Warehouse> warehouses) {
        List<String> warnings = new ArrayList<>();
        if (employee != null) {
            warnings.addAll(usableWarehouseWarnings(customer, employee, warehouses));
            if (employee.getStatus() != Employee.Status.ENABLED) {
                warnings.add("负责员工已停用，请改绑启用员工");
            }
        }
        return new CustomerResponsibleEmployeeView(customer.getId(), customer.getCode(),
                customer.getName(), customer.getStatus().name(),
                binding == null ? null : binding.getEmployeeId(),
                employee == null ? null : employee.getAccount(),
                employee == null ? null : employee.getName(),
                warnings);
    }

    /** 日常绑定警告：负责员工 OMP 可见仓不覆盖客户部分可用仓（不拦截）。 */
    private List<String> usableWarehouseWarnings(Customer customer, Employee employee,
                                                 Map<Long, Warehouse> warehouses) {
        if (employee.getOmpVisibleWarehouseIds().isEmpty()
                || customer.getUsableWarehouseIds().isEmpty()) {
            return List.of();
        }
        Set<Long> missing = new LinkedHashSet<>(customer.getUsableWarehouseIds());
        missing.removeAll(employee.getOmpVisibleWarehouseIds());
        if (missing.isEmpty()) {
            return List.of();
        }
        String names = missing.stream()
                .map(id -> warehouses.containsKey(id) ? warehouses.get(id).getCode() : "#" + id)
                .collect(Collectors.joining("、"));
        return List.of("负责员工 OMP 数据范围看不见该客户可用仓: " + names);
    }

    private void recordChange(Long tenantId, Long customerId, Long fromEmployeeId, Long toEmployeeId,
                              EmployeeCustomerBindingChange.Trigger trigger, String batchNo, Actor actor) {
        EmployeeCustomerBindingChange change = new EmployeeCustomerBindingChange();
        change.setTenantId(tenantId);
        change.setCustomerId(customerId);
        change.setFromEmployeeId(fromEmployeeId);
        change.setToEmployeeId(toEmployeeId);
        change.setTrigger(trigger);
        change.setTransferBatchNo(batchNo);
        change.setOperatorAccount(actor.account());
        change.setCreatedBy(actor.account());
        change.setUpdatedBy(actor.account());
        changeRepository.save(change);
    }

    // ---------------------------------------------------------------- 停用预览 / 确认 / 紧急

    @Transactional(readOnly = true)
    public DisablePreview previewDisable(Long tenantId, Long employeeId,
                                         Long transferTargetEmployeeId,
                                         Long fallbackAdministratorId, Actor actor) {
        require(canPreview(actor), "无员工停用预览权限");
        PreviewData data = computePreview(tenantId, employeeId, transferTargetEmployeeId,
                fallbackAdministratorId);
        Employee e = data.employee();
        boolean alreadyDisabled = e.getStatus() == Employee.Status.DISABLED;
        return new DisablePreview(e.getId(), e.getAccount(), e.getName(), e.getStatus().name(),
                alreadyDisabled, data.bindings().size(), data.inFlightTotal(),
                data.directSubordinateCount(),
                e.getId().equals(data.currentFallbackId()), data.effectiveFallbackId(),
                data.target() == null ? null : new TransferTarget(data.target().getId(),
                        data.target().getAccount(), data.target().getName(),
                        data.targetResolution(), data.targetExplanation()),
                data.transferCustomers(), data.interceptions(),
                data.blockers(), data.warnings(),
                !alreadyDisabled && data.blockers().isEmpty());
    }

    /**
     * 确认停用：单事务内以最新数据复检（预览后新绑客户一并纳入），拦截即整批
     * 回滚——不转交、不变更状态；通过则整批转交 + 逐条留痕 + 停用。
     */
    @Transactional
    public DisableResult disable(Long tenantId, Long employeeId, Long transferTargetEmployeeId,
                                 Long fallbackAdministratorId, Actor actor) {
        require(canDisable(actor), "无员工禁用权限");
        PreviewData data = computePreview(tenantId, employeeId, transferTargetEmployeeId,
                fallbackAdministratorId);
        Employee employee = data.employee();
        if (employee.getStatus() == Employee.Status.DISABLED) {
            audit(tenantId, actor, "EMPLOYEE_DISABLE_IDEMPOTENT", "Employee", employeeId,
                    "alreadyDisabled=true");
            return new DisableResult(employeeId, employee.getStatus().name(), true, false, null,
                    0, data.inFlightTotal(), null, data.currentFallbackId(), 0);
        }
        if (!data.blockers().isEmpty()) {
            String detail = data.blockers().stream().map(Blocker::message)
                    .collect(Collectors.joining("；"));
            throw new BizException(ErrorCode.EMPLOYEE_DISABLE_BLOCKED,
                    "员工停用被拦截：" + detail);
        }
        return executeDisable(tenantId, data, fallbackAdministratorId, actor, false, null);
    }

    /**
     * 紧急停用：仅最高管理员、原因必填；仍整批转交。唯一可见/目标不可达不拦，
     * 逐项落真空待办；无转交目标（或兜底本人无继任）时仍须同请求指定兜底。
     */
    @Transactional
    public DisableResult emergencyDisable(Long tenantId, Long employeeId, String reason,
                                          Long transferTargetEmployeeId,
                                          Long fallbackAdministratorId, Actor actor) {
        require(isHighestAdmin(actor), "紧急停用仅最高管理员可执行");
        if (reason == null || reason.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "紧急停用原因不能为空");
        }
        PreviewData data = computePreview(tenantId, employeeId, transferTargetEmployeeId,
                fallbackAdministratorId);
        Employee employee = data.employee();
        if (employee.getStatus() == Employee.Status.DISABLED) {
            audit(tenantId, actor, "EMPLOYEE_EMERGENCY_DISABLE_IDEMPOTENT", "Employee", employeeId,
                    "alreadyDisabled=true,reason=" + truncate(reason, 400));
            return new DisableResult(employeeId, employee.getStatus().name(), true, true, null,
                    0, data.inFlightTotal(), null, data.currentFallbackId(), 0);
        }
        boolean fallbackSelf = employeeId.equals(data.currentFallbackId());
        if ((!data.bindings().isEmpty() && data.target() == null)
                || (fallbackSelf && fallbackAdministratorId == null)) {
            throw new BizException(ErrorCode.EMPLOYEE_DISABLE_BLOCKED,
                    "紧急停用仍须转交绑定客户：请同请求指定兜底责任管理员/继任后重试");
        }
        Long todoOwner = data.target() != null ? data.target().getId()
                : data.effectiveFallbackId() != null ? data.effectiveFallbackId()
                : actor.employeeId();
        boolean needsTodo = !data.interceptions().isEmpty()
                || data.transferCustomers().stream().anyMatch(c -> !c.reachable());
        if (needsTodo && todoOwner == null) {
            throw new BizException(ErrorCode.EMPLOYEE_DISABLE_BLOCKED,
                    "紧急停用将产生数据范围真空待办：请同请求指定兜底责任管理员承接待办");
        }
        return executeDisable(tenantId, data, fallbackAdministratorId, actor, true, reason.trim());
    }

    private DisableResult executeDisable(Long tenantId, PreviewData data, Long fallbackAdministratorId,
                                         Actor actor, boolean emergency, String reason) {
        Employee employee = data.employee();
        // 同事务指定兜底/继任（预览已校验启用且非本人）
        if (fallbackAdministratorId != null
                && !fallbackAdministratorId.equals(data.currentFallbackId())) {
            Tenant tenant = tenantRepository.findById(tenantId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "租户不存在: " + tenantId));
            tenant.setResponsibilityFallbackEmployeeId(fallbackAdministratorId);
            tenantRepository.save(tenant);
            audit(tenantId, actor, "RESPONSIBILITY_FALLBACK_CHANGED", "Tenant", tenantId,
                    "from=" + data.currentFallbackId() + ",to=" + fallbackAdministratorId
                            + ",via=" + (emergency ? "emergency-disable" : "disable"));
        }

        String batchNo = data.bindings().isEmpty() ? null : newBatchNo(employee.getId());
        EmployeeCustomerBindingChange.Trigger trigger = emergency
                ? EmployeeCustomerBindingChange.Trigger.EMERGENCY_DISABLE_TRANSFER
                : EmployeeCustomerBindingChange.Trigger.DISABLE_TRANSFER;
        for (EmployeeCustomerBinding binding : data.bindings()) {
            Long from = binding.getEmployeeId();
            binding.setEmployeeId(data.target().getId());
            binding.setUpdatedBy(actor.account());
            bindingRepository.save(binding);
            recordChange(tenantId, binding.getCustomerId(), from, data.target().getId(),
                    trigger, batchNo, actor);
            audit(tenantId, actor, "CUSTOMER_RESPONSIBLE_EMPLOYEE_CHANGED", "Customer",
                    binding.getCustomerId(),
                    "from=" + from + ",to=" + data.target().getId()
                            + ",trigger=" + trigger + ",batch=" + batchNo);
        }
        bindingRepository.flush();

        long todoCount = 0;
        if (emergency) {
            todoCount = createVacuumTodos(tenantId, data, actor);
        }

        employee.setStatus(Employee.Status.DISABLED);
        employee.setUpdatedBy(actor.account());
        employeeRepository.save(employee);
        audit(tenantId, actor, emergency ? "EMPLOYEE_EMERGENCY_DISABLED" : "EMPLOYEE_DISABLED",
                "Employee", employee.getId(),
                "transferredCustomers=" + data.bindings().size()
                        + ",inFlightDocuments=" + data.inFlightTotal()
                        + ",target=" + (data.target() == null ? null : data.target().getId())
                        + ",batch=" + batchNo + ",vacuumTodos=" + todoCount
                        + (emergency ? ",reason=" + truncate(reason, 400) : ""));
        return new DisableResult(employee.getId(), employee.getStatus().name(), false, emergency,
                batchNo, data.bindings().size(), data.inFlightTotal(),
                data.target() == null ? null : data.target().getId(),
                data.effectiveFallbackId(), todoCount);
    }

    /** 紧急停用真空待办：唯一可见项 + 不可达项去重落队列，责任人 = 目标/兜底/操作者。 */
    private long createVacuumTodos(Long tenantId, PreviewData data, Actor actor) {
        Long owner = data.target() != null ? data.target().getId()
                : data.effectiveFallbackId() != null ? data.effectiveFallbackId()
                : actor.employeeId();
        Map<String, ResponsibilityVacuumTodo> todos = new LinkedHashMap<>();
        for (Interception i : data.interceptions()) {
            boolean customerDim = "VISIBLE_CUSTOMER".equals(i.dimension());
            addTodo(todos, tenantId, owner, customerDim ? i.objectId() : null,
                    customerDim ? null : i.objectId(), i.dimension(),
                    "紧急停用 " + data.employee().getAccount() + " 后数据范围真空：" + i.message(), actor);
        }
        if (data.target() != null) {
            for (TransferCustomer c : data.transferCustomers()) {
                if (c.reachable()) {
                    continue;
                }
                if (!canAccessCustomer(data.target(), c.customerId())) {
                    addTodo(todos, tenantId, owner, c.customerId(), null, "VISIBLE_CUSTOMER",
                            "紧急停用转交后目标 " + data.target().getAccount()
                                    + " 数据范围看不见绑定客户 " + c.customerCode()
                                    + "，请扩可见客户范围", actor);
                }
                InFlight flight = data.inFlight().get(c.customerId());
                if (flight != null) {
                    for (WarehouseReach reach : flight.reaches) {
                        if (!canAccessWarehouse(data.target(), reach.dimension(), reach.warehouseId())) {
                            addTodo(todos, tenantId, owner, c.customerId(), reach.warehouseId(),
                                    reach.dimension(),
                                    "紧急停用转交后目标 " + data.target().getAccount() + " 的 "
                                            + reach.dimension() + " 数据范围看不见客户 "
                                            + c.customerCode() + " 在途单据（" + reach.docType()
                                            + "）所在仓，请扩数据范围", actor);
                        }
                    }
                }
            }
        }
        todoRepository.saveAll(todos.values());
        for (ResponsibilityVacuumTodo todo : todos.values()) {
            audit(tenantId, actor, "RESPONSIBILITY_VACUUM_TODO_CREATED",
                    "ResponsibilityVacuumTodo", todo.getId(),
                    "owner=" + owner + ",dimension=" + todo.getDimension()
                            + ",customer=" + todo.getCustomerId()
                            + ",warehouse=" + todo.getWarehouseId());
        }
        return todos.size();
    }

    private void addTodo(Map<String, ResponsibilityVacuumTodo> todos, Long tenantId, Long owner,
                         Long customerId, Long warehouseId, String dimension,
                         String reason, Actor actor) {
        String key = dimension + "|" + customerId + "|" + warehouseId;
        todos.computeIfAbsent(key, k -> {
            ResponsibilityVacuumTodo todo = new ResponsibilityVacuumTodo();
            todo.setTenantId(tenantId);
            todo.setEmployeeId(owner);
            todo.setCustomerId(customerId);
            todo.setWarehouseId(warehouseId);
            todo.setDimension(ResponsibilityVacuumTodo.Dimension.valueOf(dimension));
            todo.setReason(truncate(reason, 500));
            todo.setCreatedBy(actor.account());
            todo.setUpdatedBy(actor.account());
            return todo;
        });
    }

    /** 重新启用：不拉回已转交客户（P0011）；幂等。 */
    @Transactional
    public EmployeeView enableEmployee(Long tenantId, Long employeeId, Actor actor) {
        require(isEmployeeAdmin(actor) || covers(actor, "OMP-4.1.6"), "无员工启用权限");
        Employee employee = requireEmployee(tenantId, employeeId);
        if (employee.getStatus() != Employee.Status.ENABLED) {
            employee.setStatus(Employee.Status.ENABLED);
            employee.setUpdatedBy(actor.account());
            employeeRepository.save(employee);
            audit(tenantId, actor, "EMPLOYEE_ENABLED", "Employee", employeeId,
                    "bindingsNotPulledBack=true");
        }
        return employeeView(tenantId, employee);
    }

    // ---------------------------------------------------------------- 真空待办队列

    @Transactional(readOnly = true)
    public List<VacuumTodoView> listVacuumTodos(Long tenantId, String status,
                                                Long employeeId, Actor actor) {
        ResponsibilityVacuumTodo.Status parsed = null;
        if (status != null && !status.isBlank()) {
            try {
                parsed = ResponsibilityVacuumTodo.Status.valueOf(status.trim());
            } catch (IllegalArgumentException ex) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "待办状态非法: " + status + "（PENDING/RESOLVED）");
            }
        }
        Long scopeEmployeeId = employeeId;
        if (!actor.systemAdmin() && !isEmployeeAdmin(actor)) {
            // 非管理员只见自己名下待办
            if (employeeId != null && !employeeId.equals(actor.employeeId())) {
                throw new BizException(ErrorCode.FORBIDDEN, "只能查看自己名下的数据范围真空待办");
            }
            scopeEmployeeId = actor.employeeId();
        }
        List<ResponsibilityVacuumTodo> rows;
        if (scopeEmployeeId != null && parsed != null) {
            rows = todoRepository.findByTenantIdAndEmployeeIdAndStatusOrderByIdDesc(
                    tenantId, scopeEmployeeId, parsed);
        } else if (scopeEmployeeId != null) {
            rows = todoRepository.findByTenantIdAndEmployeeIdOrderByIdDesc(tenantId, scopeEmployeeId);
        } else if (parsed != null) {
            rows = todoRepository.findByTenantIdAndStatusOrderByIdDesc(tenantId, parsed);
        } else {
            rows = todoRepository.findByTenantIdOrderByIdDesc(tenantId);
        }
        Map<Long, Employee> employees = employeeRepository.findByTenantId(tenantId).stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity(), (a, b) -> a));
        return rows.stream().map(t -> new VacuumTodoView(t.getId(), t.getEmployeeId(),
                employees.containsKey(t.getEmployeeId())
                        ? employees.get(t.getEmployeeId()).getAccount() : null,
                t.getCustomerId(), t.getWarehouseId(), t.getDimension().name(), t.getReason(),
                t.getStatus().name(), t.getResolvedBy(), t.getResolvedAt(), t.getCreatedAt()))
                .toList();
    }

    @Transactional
    public VacuumTodoView resolveVacuumTodo(Long tenantId, Long todoId, String note, Actor actor) {
        ResponsibilityVacuumTodo todo = todoRepository.findByTenantIdAndId(tenantId, todoId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "真空待办不存在: " + todoId));
        require(actor.systemAdmin() || isEmployeeAdmin(actor)
                        || todo.getEmployeeId().equals(actor.employeeId()),
                "只能出清自己名下的数据范围真空待办");
        if (todo.getStatus() != ResponsibilityVacuumTodo.Status.RESOLVED) {
            todo.setStatus(ResponsibilityVacuumTodo.Status.RESOLVED);
            todo.setResolvedBy(actor.account());
            todo.setResolvedAt(Instant.now());
            todo.setUpdatedBy(actor.account());
            todoRepository.save(todo);
            audit(tenantId, actor, "RESPONSIBILITY_VACUUM_TODO_RESOLVED",
                    "ResponsibilityVacuumTodo", todoId,
                    note == null || note.isBlank() ? null : "note=" + truncate(note.trim(), 400));
        }
        Employee owner = employeeRepository.findByTenantIdAndId(tenantId, todo.getEmployeeId())
                .orElse(null);
        return new VacuumTodoView(todo.getId(), todo.getEmployeeId(),
                owner == null ? null : owner.getAccount(), todo.getCustomerId(),
                todo.getWarehouseId(), todo.getDimension().name(), todo.getReason(),
                todo.getStatus().name(), todo.getResolvedBy(), todo.getResolvedAt(),
                todo.getCreatedAt());
    }

    // ---------------------------------------------------------------- 预览计算

    private PreviewData computePreview(Long tenantId, Long employeeId,
                                       Long transferTargetEmployeeId,
                                       Long fallbackAdministratorId) {
        Employee employee = requireEmployee(tenantId, employeeId);
        List<Employee> all = employeeRepository.findByTenantId(tenantId);
        Map<Long, Employee> employees = all.stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity(), (a, b) -> a));
        List<EmployeeCustomerBinding> bindings = bindingRepository
                .findByTenantIdAndEmployeeIdOrderByCustomerIdAsc(tenantId, employeeId);
        Map<Long, Customer> boundCustomers = new HashMap<>();
        for (EmployeeCustomerBinding b : bindings) {
            customerRepository.findByTenantIdAndId(tenantId, b.getCustomerId())
                    .ifPresent(c -> boundCustomers.put(c.getId(), c));
        }
        Map<Long, InFlight> inFlight = inFlightByCustomer(tenantId,
                bindings.stream().map(EmployeeCustomerBinding::getCustomerId).toList());

        List<String> warnings = new ArrayList<>();
        List<Blocker> blockers = new ArrayList<>();

        Long currentFallbackId = tenantRepository.findById(tenantId)
                .map(Tenant::getResponsibilityFallbackEmployeeId).orElse(null);
        Long effectiveFallbackId = currentFallbackId;
        if (fallbackAdministratorId != null) {
            if (fallbackAdministratorId.equals(employeeId)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "兜底责任管理员不可指定为被停用员工本人");
            }
            requireEnabledEmployee(tenantId, fallbackAdministratorId, "兜底责任管理员");
            effectiveFallbackId = fallbackAdministratorId;
        }
        Employee effectiveFallback = effectiveFallbackId == null ? null
                : employees.get(effectiveFallbackId);
        if (effectiveFallback != null
                && (effectiveFallback.getStatus() != Employee.Status.ENABLED
                || effectiveFallback.getId().equals(employeeId))) {
            warnings.add("当前兜底责任管理员不可用（已停用或为被停用员工本人），请重新指定");
            effectiveFallback = null;
            effectiveFallbackId = null;
        }

        // 祖先链（直接上级起，防环截断）
        List<Employee> ancestors = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        seen.add(employeeId);
        Long cursor = employee.getSuperiorEmployeeId();
        while (cursor != null && seen.add(cursor)) {
            Employee ancestor = employees.get(cursor);
            if (ancestor == null) {
                warnings.add("上级链存在缺失员工 id=" + cursor + "，解析跳过");
                break;
            }
            ancestors.add(ancestor);
            cursor = ancestor.getSuperiorEmployeeId();
        }
        if (!ancestors.isEmpty() && ancestors.get(0).getStatus() != Employee.Status.ENABLED) {
            warnings.add("直接上级 " + ancestors.get(0).getAccount()
                    + " 已停用，转交目标沿上级链上溯");
        }

        Employee target;
        String resolution;
        String explanation;
        if (transferTargetEmployeeId != null) {
            target = requireEnabledEmployee(tenantId, transferTargetEmployeeId, "转交目标");
            if (transferTargetEmployeeId.equals(employeeId)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "转交目标不可为被停用员工本人");
            }
            boolean isAncestor = ancestors.stream()
                    .anyMatch(a -> a.getId().equals(transferTargetEmployeeId));
            boolean isFallback = transferTargetEmployeeId.equals(effectiveFallbackId);
            if (!isAncestor && !isFallback) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "转交目标只能改选启用祖先或兜底责任管理员");
            }
            resolution = isAncestor ? "MANUAL_ANCESTOR" : "MANUAL_FALLBACK";
            explanation = isAncestor ? "人工改选启用祖先 " + target.getAccount()
                    : "人工改选兜底责任管理员 " + target.getAccount();
        } else {
            Employee firstEnabledAncestor = ancestors.stream()
                    .filter(a -> a.getStatus() == Employee.Status.ENABLED)
                    .findFirst().orElse(null);
            if (firstEnabledAncestor != null) {
                target = firstEnabledAncestor;
                boolean direct = !ancestors.isEmpty()
                        && ancestors.get(0).getId().equals(target.getId());
                resolution = direct ? "DIRECT_SUPERIOR" : "NEAREST_ENABLED_ANCESTOR";
                explanation = direct ? "直接上级 " + target.getAccount()
                        : "直接上级不可用，最近启用祖先 " + target.getAccount();
            } else if (effectiveFallback != null) {
                target = effectiveFallback;
                resolution = "FALLBACK_ADMINISTRATOR";
                explanation = "无启用上级，兜底责任管理员 " + target.getAccount();
            } else {
                target = null;
                resolution = null;
                explanation = null;
            }
        }

        // 转交客户可达性
        Map<Long, Warehouse> warehouses = warehouseRepository.findByTenantId(tenantId).stream()
                .collect(Collectors.toMap(Warehouse::getId, Function.identity(), (a, b) -> a));
        List<TransferCustomer> transferCustomers = new ArrayList<>();
        for (EmployeeCustomerBinding b : bindings) {
            Customer c = boundCustomers.get(b.getCustomerId());
            InFlight flight = inFlight.getOrDefault(b.getCustomerId(), new InFlight());
            List<String> reasons = new ArrayList<>();
            if (target == null) {
                reasons.add("无转交目标（无启用上级且未指定兜底责任管理员）");
            } else {
                if (!canAccessCustomer(target, b.getCustomerId())) {
                    reasons.add("转交目标 " + target.getAccount() + " 可见客户范围看不见该客户");
                }
                for (WarehouseReach reach : flight.reaches) {
                    if (!canAccessWarehouse(target, reach.dimension(), reach.warehouseId())) {
                        Warehouse w = warehouses.get(reach.warehouseId());
                        reasons.add("转交目标 " + target.getAccount() + " 的 " + reach.dimension()
                                + " 范围看不见在途单据（" + reach.docType() + "）所在仓 "
                                + (w == null ? "#" + reach.warehouseId() : w.getCode()));
                    }
                }
            }
            transferCustomers.add(new TransferCustomer(b.getCustomerId(),
                    c == null ? "#" + b.getCustomerId() : c.getCode(),
                    c == null ? "客户#" + b.getCustomerId() : c.getName(),
                    c == null ? "UNKNOWN" : c.getStatus().name(),
                    flight.count, reasons.isEmpty(), reasons));
            if (target != null && c != null) {
                warnings.addAll(usableWarehouseWarnings(c, target, warehouses).stream()
                        .map(w -> "客户 " + c.getCode() + "：" + w).toList());
            }
        }
        if (target != null && target.getRoleId() != null) {
            PlatformRole role = roleRepository.findByTenantIdAndId(tenantId, target.getRoleId())
                    .orElse(null);
            boolean hasCustomerMenu = role != null && role.getOmpPermissions().stream()
                    .anyMatch(p -> p.equals("OMP-1") || p.equals("OMP-1.1")
                            || p.startsWith("OMP-1.1."));
            if (!hasCustomerMenu) {
                warnings.add("转交目标 " + target.getAccount()
                        + " 角色无客户列表菜单权限（数据范围口径不拦，菜单面需另行确认）");
            }
        }

        // 唯一可见人三维
        List<Employee> otherEnabled = all.stream()
                .filter(e -> e.getStatus() == Employee.Status.ENABLED
                        && !e.getId().equals(employeeId))
                .toList();
        boolean selfEnabled = employee.getStatus() == Employee.Status.ENABLED;
        List<Interception> interceptions = new ArrayList<>();
        if (selfEnabled) {
            for (Warehouse w : warehouses.values().stream()
                    .filter(Warehouse::isEnabled)
                    .sorted(Comparator.comparing(Warehouse::getId)).toList()) {
                if (canAccessWarehouse(employee, "WMS_WAREHOUSE", w.getId())
                        && otherEnabled.stream().noneMatch(
                                e -> canAccessWarehouse(e, "WMS_WAREHOUSE", w.getId()))) {
                    interceptions.add(new Interception("WMS_WAREHOUSE", w.getId(), w.getCode(),
                            w.getName(), "仓库 " + w.getCode() + "（" + w.getName()
                            + "）WMS 维仅 " + employee.getAccount()
                            + " 可见，请先扩 WMS 数据范围给接替人"));
                }
                if (canAccessWarehouse(employee, "OMP_WAREHOUSE", w.getId())
                        && otherEnabled.stream().noneMatch(
                                e -> canAccessWarehouse(e, "OMP_WAREHOUSE", w.getId()))) {
                    interceptions.add(new Interception("OMP_WAREHOUSE", w.getId(), w.getCode(),
                            w.getName(), "仓库 " + w.getCode() + "（" + w.getName()
                            + "）OMP 维仅 " + employee.getAccount()
                            + " 可见，请先扩 OMP 数据范围给接替人"));
                }
            }
            for (Customer c : customerRepository.findByTenantIdAndDeletedFalse(tenantId).stream()
                    .filter(c -> c.getStatus() != Customer.Status.DISABLED)
                    .sorted(Comparator.comparing(Customer::getId)).toList()) {
                if (canAccessCustomer(employee, c.getId())
                        && otherEnabled.stream().noneMatch(e -> canAccessCustomer(e, c.getId()))) {
                    // 客户维命中随绑定转交解除不拦截（P0011 §六.2）：转交目标为启用员工、
                    // 已计入 otherEnabled，目标可达时本判定不命中——原 clearedInterceptions
                    // 呈现字段恒空（QA 第 47 轮 S3），契约 v1.0.29 移除，结果口径不变。
                    interceptions.add(new Interception("VISIBLE_CUSTOMER", c.getId(), c.getCode(),
                            c.getName(), "客户 " + c.getCode() + "（" + c.getName() + "）仅 "
                            + employee.getAccount() + " 可见，请先扩可见客户范围给接替人"));
                }
            }
        }

        long directSubordinates = all.stream()
                .filter(e -> employeeId.equals(e.getSuperiorEmployeeId())).count();
        if (directSubordinates > 0) {
            warnings.add("名下有 " + directSubordinates
                    + " 名直属下属，停用不自动改派其上级关系，请另行维护");
        }

        if (!selfEnabled) {
            blockers.add(new Blocker("ALREADY_DISABLED", "员工已停用，重复停用为幂等无操作",
                    null, employeeId));
        }
        if (!bindings.isEmpty() && target == null) {
            if (effectiveFallbackId == null) {
                blockers.add(new Blocker("FALLBACK_NOT_DESIGNATED",
                        "无启用上级且未指定兜底责任管理员，请先指定兜底后再停用", null, null));
            } else {
                blockers.add(new Blocker("NO_TRANSFER_TARGET", "无可用转交目标", null, null));
            }
        }
        if (employeeId.equals(currentFallbackId) && fallbackAdministratorId == null) {
            blockers.add(new Blocker("FALLBACK_SUCCESSOR_REQUIRED",
                    "该员工为兜底责任管理员，停用前须先指定继任兜底管理员", null, employeeId));
        }
        for (TransferCustomer c : transferCustomers) {
            if (!c.reachable() && target != null) {
                blockers.add(new Blocker("TRANSFER_TARGET_UNREACHABLE",
                        "客户 " + c.customerCode() + " 转交目标不可达："
                                + String.join("；", c.unreachableReasons()),
                        null, c.customerId()));
            }
        }
        for (Interception i : interceptions) {
            String code = switch (i.dimension()) {
                case "WMS_WAREHOUSE" -> "SOLE_VISIBLE_WMS_WAREHOUSE";
                case "OMP_WAREHOUSE" -> "SOLE_VISIBLE_OMP_WAREHOUSE";
                default -> "SOLE_VISIBLE_CUSTOMER";
            };
            blockers.add(new Blocker(code, i.message(), i.dimension(), i.objectId()));
        }

        return new PreviewData(employee, employees, bindings, boundCustomers, inFlight,
                target, resolution, explanation, currentFallbackId, effectiveFallbackId,
                transferCustomers, interceptions, blockers, warnings,
                directSubordinates);
    }

    // ---------------------------------------------------------------- 在途单据

    /**
     * 在途单据计数（P0011 §四类型/状态集）：按客户聚合计数 + 主队列端仓可达集
     * （仓内作业 WMS 维、费用单/账单 OMP 维、充值无仓）。原生 SQL 直查表，
     * 状态集与实体枚举逐值对齐；认领单未认领（customer_id 空）不计入任何客户。
     */
    private Map<Long, InFlight> inFlightByCustomer(Long tenantId, List<Long> customerIds) {
        Map<Long, InFlight> result = new HashMap<>();
        if (customerIds.isEmpty()) {
            return result;
        }
        String in = customerIds.stream().map(id -> "?").collect(Collectors.joining(","));
        // {docType, dimension, sqlTemplate}：%IN% = 客户占位符串
        String[][] queries = {
                {"入库单", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from in_inbound_order"
                                + " where tenant_id=? and customer_id in (%IN%) and status in"
                                + " ('DRAFT','PENDING_REVIEW','REJECTED','SUBMITTED','RECEIVING',"
                                + "'RECEIVED','PUTAWAY_IN_PROGRESS','CANCELLING')"
                                + " group by customer_id, warehouse_id"},
                {"上架单", "WMS_WAREHOUSE",
                        "select io.customer_id, io.warehouse_id, count(*) from in_putaway_order po"
                                + " join in_inbound_order io on io.id=po.inbound_order_id"
                                + " and io.tenant_id=po.tenant_id"
                                + " where po.tenant_id=? and io.customer_id in (%IN%)"
                                + " and po.status in ('PENDING','IN_PROGRESS')"
                                + " group by io.customer_id, io.warehouse_id"},
                {"入库差异", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from in_inbound_discrepancy"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status='PENDING_CONFIRM' group by customer_id, warehouse_id"},
                {"认领单", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from in_claim_order"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status in ('PENDING_CLAIM','CLAIMED')"
                                + " group by customer_id, warehouse_id"},
                {"异常件", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from in_exception_parcel"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status in ('PENDING','DESTRUCTION_PENDING')"
                                + " group by customer_id, warehouse_id"},
                {"退件单", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from in_return_order"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status in ('FORECAST','RECEIVED','COUNTING','COUNTED')"
                                + " group by customer_id, warehouse_id"},
                {"换标作业", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from in_relabel_work_record"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status in ('PENDING','TO_PICK','PROCESSING')"
                                + " group by customer_id, warehouse_id"},
                {"次品处置", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from in_defective_disposal"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status='PENDING_APPROVAL' group by customer_id, warehouse_id"},
                {"销毁审核", "WMS_WAREHOUSE",
                        "select ro.customer_id, ro.warehouse_id, count(*) from in_destruction_audit da"
                                + " join in_return_order ro on ro.id=da.return_order_id"
                                + " and ro.tenant_id=da.tenant_id"
                                + " where da.tenant_id=? and ro.customer_id in (%IN%)"
                                + " and da.status='PENDING_APPROVAL'"
                                + " group by ro.customer_id, ro.warehouse_id"},
                {"出库单", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from out_outbound_order"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and oms_status not in ('SHIPPED','CANCELLED')"
                                + " and (oms_status in ('DRAFT','PENDING_SUBMIT','WAREHOUSE_PROCESSING',"
                                + "'ABNORMAL') or wms_status='ABNORMAL_HOLD')"
                                + " group by customer_id, warehouse_id"},
                {"出库异常", "WMS_WAREHOUSE",
                        "select oo.customer_id, oo.warehouse_id, count(*) from out_exception oe"
                                + " join out_outbound_order oo on oo.id=oe.outbound_order_id"
                                + " and oo.tenant_id=oe.tenant_id"
                                + " where oe.tenant_id=? and oo.customer_id in (%IN%)"
                                + " and oe.status='OPEN' group by oo.customer_id, oo.warehouse_id"},
                {"拦截申请", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from out_interception_request"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status='REQUESTED' group by customer_id, warehouse_id"},
                {"转运单", "WMS_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from out_transshipment_order"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status in ('DRAFT','PENDING_RECEIPT','PARTIALLY_RECEIVED',"
                                + "'RECEIVED','PARTIALLY_SHIPPED')"
                                + " group by customer_id, warehouse_id"},
                {"费用单", "OMP_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from in_fee_document"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status in ('UNBILLED','BILLED')"
                                + " group by customer_id, warehouse_id"},
                {"账单", "OMP_WAREHOUSE",
                        "select customer_id, warehouse_id, count(*) from bl_bill"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status in ('UNRECONCILED','RECONCILING','RECONCILED')"
                                + " group by customer_id, warehouse_id"},
                {"充值单", "OMP_WAREHOUSE",
                        "select customer_id, null, count(*) from bl_recharge_order"
                                + " where tenant_id=? and customer_id in (%IN%)"
                                + " and status='PENDING' group by customer_id"},
        };
        for (String[] q : queries) {
            var query = entityManager.createNativeQuery(q[2].replace("%IN%", in));
            query.setParameter(1, tenantId);
            for (int i = 0; i < customerIds.size(); i++) {
                query.setParameter(2 + i, customerIds.get(i));
            }
            for (Object row : query.getResultList()) {
                Object[] cols = (Object[]) row;
                Long customerId = ((Number) cols[0]).longValue();
                Long warehouseId = cols[1] == null ? null : ((Number) cols[1]).longValue();
                long count = ((Number) cols[2]).longValue();
                InFlight flight = result.computeIfAbsent(customerId, k -> new InFlight());
                flight.count += count;
                if (warehouseId != null) {
                    flight.reaches.add(new WarehouseReach(q[1], warehouseId, q[0]));
                }
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- 基础助手

    private Employee requireEmployee(Long tenantId, Long employeeId) {
        if (employeeId == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "员工 id 不能为空");
        }
        return employeeRepository.findByTenantIdAndId(tenantId, employeeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "员工不存在: " + employeeId));
    }

    private Employee requireEnabledEmployee(Long tenantId, Long employeeId, String roleLabel) {
        Employee employee = requireEmployee(tenantId, employeeId);
        if (employee.getStatus() != Employee.Status.ENABLED) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    roleLabel + "已停用，不可指派: " + employee.getAccount());
        }
        return employee;
    }

    private Customer requireCustomer(Long tenantId, Long customerId) {
        return customerRepository.findByTenantIdAndId(tenantId, customerId)
                .filter(c -> !c.isDeleted())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId));
    }

    private boolean canAccessCustomer(Employee employee, Long customerId) {
        return employee.getVisibleCustomerIds().isEmpty()
                || employee.getVisibleCustomerIds().contains(customerId);
    }

    private boolean canAccessWarehouse(Employee employee, String dimension, Long warehouseId) {
        Set<Long> scope = "WMS_WAREHOUSE".equals(dimension)
                ? employee.getWmsVisibleWarehouseIds()
                : employee.getOmpVisibleWarehouseIds();
        return scope.isEmpty() || scope.contains(warehouseId);
    }

    private void audit(Long tenantId, Actor actor, String action, String targetType,
                       Long targetId, String detail) {
        auditService.record(tenantId, "EMPLOYEE", actor.account(), action, targetType,
                targetId == null ? null : String.valueOf(targetId),
                detail == null ? null : truncate(detail, 1000));
    }

    private String newBatchNo(Long employeeId) {
        String ts = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
                .withZone(ZoneOffset.UTC).format(Instant.now());
        return "EMP-DISABLE-" + employeeId + "-" + ts + "-"
                + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    private String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}
