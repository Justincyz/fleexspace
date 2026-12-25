package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.CustomerApiKey;
import com.fleexspace.masterdata.repo.CustomerApiKeyRepository;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 客户（WP-02）。
 * 创建：系统生成客户代码 + 同步创建 OMS 管理员账号 + 自动生成 1 对 API Key（规格 §4.1，
 * TC-WP02-002 显式决定：API Key 保留、系统产品 ceshi 不复刻），初始状态 = 待激活。
 * 状态机：待激活 → 可用；可用 → 停用；停用 → 可用。其余流转一律拒绝。
 * 删除为软删：业务列表不可见，但客户代码永久保留、永不复用（TC-WP01-012）。
 * WMS 口径：客户筛选默认隐藏停用客户（实测），includeDisabled=true 才展示。
 */
@Service
public class CustomerService {

    private final CustomerRepository customerRepository;
    private final WarehouseRepository warehouseRepository;
    private final CustomerApiKeyRepository apiKeyRepository;
    private final CodeGenerator codeGenerator;
    private final OmsAccountService omsAccountService;
    private final AuditService auditService;

    public CustomerService(CustomerRepository customerRepository,
                           WarehouseRepository warehouseRepository,
                           CustomerApiKeyRepository apiKeyRepository,
                           CodeGenerator codeGenerator,
                           OmsAccountService omsAccountService,
                           AuditService auditService) {
        this.customerRepository = customerRepository;
        this.warehouseRepository = warehouseRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.codeGenerator = codeGenerator;
        this.omsAccountService = omsAccountService;
        this.auditService = auditService;
    }

    public record CreateCustomerCommand(String name, String company, String country,
                                        String adminAccount, String adminRawPassword,
                                        String adminEmail, String adminPhone,
                                        boolean productReviewExempt,
                                        Set<Long> usableWarehouseIds,
                                        String contactEmail, String contactPhone) {
    }

    @Transactional
    public Customer createCustomer(Long tenantId, CreateCustomerCommand cmd, String operator) {
        // OMS 管理员账号在租户内唯一：先行校验并抛业务错误，DB 唯一约束仅作兜底
        if (customerRepository.existsByTenantIdAndAdminAccount(tenantId, cmd.adminAccount())) {
            throw new BizException(ErrorCode.DUPLICATE_CODE,
                    "OMS 管理员账号已存在: " + cmd.adminAccount());
        }
        String code = codeGenerator.nextCustomerCode(tenantId);
        Customer customer = new Customer();
        customer.setTenantId(tenantId);
        customer.setCode(code);
        customer.setName(cmd.name());
        customer.setCompany(cmd.company());
        customer.setCountry(cmd.country());
        customer.setAdminAccount(cmd.adminAccount());
        customer.setProductReviewExempt(cmd.productReviewExempt());
        if (cmd.usableWarehouseIds() != null) {
            // 防御性拷贝：不可变集合落实体集合字段会在 merge 时炸（同 EmployeeService 口径）
            customer.setUsableWarehouseIds(new java.util.HashSet<>(cmd.usableWarehouseIds()));
        }
        customer.setContactEmail(cmd.contactEmail());
        customer.setContactPhone(cmd.contactPhone());
        customer.setStatus(Customer.Status.PENDING_ACTIVATION);
        customer.setCreatedBy(operator);
        Customer saved = customerRepository.save(customer);

        // 创建客户即生成 OMS 管理员账号（领星实测口径；系统产品 ceshi 不复刻，规格 §4.1）
        omsAccountService.createAdminAccount(tenantId, saved.getId(), cmd.adminAccount(),
                cmd.adminRawPassword(), cmd.adminEmail(), cmd.adminPhone());

        // 自动产物显式决定（TC-WP02-002 / 规格 §4.1）：生成 1 对 API Key；系统产品 ceshi 不生成
        CustomerApiKey apiKey = new CustomerApiKey();
        apiKey.setTenantId(tenantId);
        apiKey.setCustomerId(saved.getId());
        apiKey.setAppKey("AK" + UUID.randomUUID().toString().replace("-", "").substring(0, 24).toUpperCase());
        apiKey.setAppSecret(UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        apiKey.setRemark("系统自动生成");
        apiKey.setCreatedBy(operator);
        apiKeyRepository.save(apiKey);

        auditService.record(tenantId, "EMPLOYEE", operator, "CUSTOMER_CREATED",
                "Customer", String.valueOf(saved.getId()), "code=" + code);
        return saved;
    }

    /** 客户的 API 密钥对（OMS 头像 → API 信息数据源）。 */
    @Transactional(readOnly = true)
    public List<CustomerApiKey> listApiKeys(Long tenantId, Long customerId) {
        return apiKeyRepository.findByTenantIdAndCustomerId(tenantId, customerId);
    }

    /**
     * 软删客户（TC-WP01-012）：置 deleted 后业务列表不可见；
     * 代码保留占用——此后任何同代码都视为已存在，序号生成单调递增、永不回头复用。
     */
    @Transactional
    public void softDeleteCustomer(Long tenantId, Long customerId, String operator) {
        Customer customer = getCustomer(tenantId, customerId);
        customer.setDeleted(true);
        customer.setUpdatedBy(operator);
        customerRepository.save(customer);
        auditService.record(tenantId, "EMPLOYEE", operator, "CUSTOMER_DELETED",
                "Customer", String.valueOf(customerId), "code=" + customer.getCode());
    }

    /** 代码是否被占用：含软删客户在内全量校验（软删不释放代码）。 */
    @Transactional(readOnly = true)
    public boolean isCodeTaken(Long tenantId, String code) {
        return customerRepository.existsByTenantIdAndCode(tenantId, code);
    }

    /**
     * 客户资料更新入参（深挖二十轮，契约 OMP v1.0.56，承接 frontend §114 登记）：
     * null 维不改；可空维（company/country/contactEmail/contactPhone）空串清除；
     * name 非 null 时空白拒绝。code/adminAccount 不可改、status 走状态端点、
     * 余额/预警/授信/限制下单各有专用维护面，均不在本命令内。
     */
    public record UpdateCustomerCommand(String name, String company, String country,
                                        Boolean productReviewExempt,
                                        Set<Long> usableWarehouseIds,
                                        String contactEmail, String contactPhone) {
    }

    /**
     * 客户资料更新：行锁串行化（与状态流转/软删并发不互相覆盖）；软删客户拒绝编辑
     * （业务列表已消失，改资料无落点）；可用仓库逐个校验本租户真实存在，不落悬空引用；
     * 审计 CUSTOMER_UPDATED detail 只记变更字段名，不落联系方式等原文。
     */
    @Transactional
    public Customer updateCustomer(Long tenantId, Long customerId, UpdateCustomerCommand cmd,
                                   String operator) {
        Customer customer = customerRepository.findByTenantIdAndIdForUpdate(tenantId, customerId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId));
        if (customer.isDeleted()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "客户已删除，不可编辑资料: " + customer.getCode());
        }
        java.util.List<String> changed = new java.util.ArrayList<>();
        if (cmd.name() != null) {
            String name = cmd.name().trim();
            if (name.isEmpty()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "客户名称不能为空");
            }
            if (name.length() > 128) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "客户名称不能超过 128 个字符");
            }
            customer.setName(name);
            changed.add("name");
        }
        if (cmd.company() != null) {
            customer.setCompany(blankToNull(cmd.company(), 256, "公司"));
            changed.add("company");
        }
        if (cmd.country() != null) {
            customer.setCountry(blankToNull(cmd.country(), 8, "国家"));
            changed.add("country");
        }
        if (cmd.productReviewExempt() != null) {
            customer.setProductReviewExempt(cmd.productReviewExempt());
            changed.add("productReviewExempt");
        }
        if (cmd.usableWarehouseIds() != null) {
            for (Long warehouseId : cmd.usableWarehouseIds()) {
                if (warehouseId == null
                        || warehouseRepository.findByTenantIdAndId(tenantId, warehouseId).isEmpty()) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "可用仓库不存在: " + warehouseId);
                }
            }
            customer.setUsableWarehouseIds(new java.util.HashSet<>(cmd.usableWarehouseIds()));
            changed.add("usableWarehouseIds");
        }
        if (cmd.contactEmail() != null) {
            customer.setContactEmail(blankToNull(cmd.contactEmail(), 128, "联系邮箱"));
            changed.add("contactEmail");
        }
        if (cmd.contactPhone() != null) {
            customer.setContactPhone(blankToNull(cmd.contactPhone(), 32, "联系电话"));
            changed.add("contactPhone");
        }
        customer.setUpdatedBy(operator);
        Customer saved = customerRepository.save(customer);
        auditService.record(tenantId, "EMPLOYEE", operator, "CUSTOMER_UPDATED",
                "Customer", String.valueOf(customerId),
                "code=" + customer.getCode() + " fields=" + String.join(",", changed));
        return saved;
    }

    /** 可空资料维归一：空串清除为 null；超列长明示拒绝，不让 DB 报错冒充 500。 */
    private static String blankToNull(String value, int maxLength, String label) {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxLength) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    label + "不能超过 " + maxLength + " 个字符");
        }
        return trimmed;
    }

    /** 客户级联系方式维护（资料层）：只动客户资料，不影响任何子账号个人中心回显（F5）。 */
    @Transactional
    public void updateContact(Long tenantId, Long customerId, String contactEmail,
                              String contactPhone, String operator) {
        Customer customer = getCustomer(tenantId, customerId);
        customer.setContactEmail(contactEmail);
        customer.setContactPhone(contactPhone);
        customer.setUpdatedBy(operator);
        customerRepository.save(customer);
        // 深挖二十轮：联系方式维护此前零审计；detail 只记字段名，不落邮箱/电话原文
        auditService.record(tenantId, "EMPLOYEE", operator, "CUSTOMER_CONTACT_UPDATED",
                "Customer", String.valueOf(customerId),
                "code=" + customer.getCode() + " fields=contactEmail,contactPhone");
    }

    /** 多币种余额（字段层）：任意币种并存，互不覆盖（TC-WP01-013）。 */
    @Transactional
    public void updateBalance(Long tenantId, Long customerId, String currency,
                              BigDecimal amount, String operator) {
        Customer customer = getCustomer(tenantId, customerId);
        customer.getBalances().put(currency, amount);
        customer.setUpdatedBy(operator);
        customerRepository.save(customer);
        auditService.record(tenantId, "EMPLOYEE", operator, "CUSTOMER_BALANCE_UPDATED",
                "Customer", String.valueOf(customerId), currency + "=" + amount);
    }

    /**
     * 限制下单金额维护（TC-WP06-004 保存口径，WP-09）：防误操作交互落服务层——
     * 入参为 null 表示「未填写」→ 不保存、原值不变（领星实测：空确认不生效）；
     * 显式传 0 才表示清除限制（不限）；正数设为限制值。执行点在出库提交试算校验
     * 与扣费环节二次复核（D0007，见 OutboundService）。
     */
    @Transactional
    public Customer updateOrderLimitAmount(Long tenantId, Long customerId, BigDecimal amount, String operator) {
        Customer customer = getCustomer(tenantId, customerId);
        if (amount == null) {
            return customer;
        }
        if (amount.signum() < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "限制下单金额不可为负");
        }
        customer.setOrderLimitAmount(amount);
        customer.setUpdatedBy(operator);
        customer = customerRepository.save(customer);
        auditService.record(tenantId, "EMPLOYEE", operator, "CUSTOMER_ORDER_LIMIT_UPDATED",
                "Customer", String.valueOf(customerId), "orderLimitAmount=" + amount.toPlainString());
        return customer;
    }

    /**
     * 预警余额维护（TC-WP07-023 设值腿，计费侧端点补齐包）：可下单金额低于预警余额时落
     * BALANCE 预警（BalanceWarningService 消费，null = 未配置不预警）。本端点是显式设置面：
     * 传 null 表示清除为「未配置」（与 updateOrderLimitAmount 的「空不保存」不同——预警余额的
     * 未配置本身是合法终态，运营需要可达的清除路径）；负数拒绝。落操作日志。
     */
    @Transactional
    public Customer updateWarningBalance(Long tenantId, Long customerId, BigDecimal amount, String operator) {
        Customer customer = getCustomer(tenantId, customerId);
        if (amount != null && amount.signum() < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "预警余额不可为负");
        }
        customer.setWarningBalance(amount);
        customer.setUpdatedBy(operator);
        customer = customerRepository.save(customer);
        auditService.record(tenantId, "EMPLOYEE", operator, "CUSTOMER_WARNING_BALANCE_UPDATED",
                "Customer", String.valueOf(customerId),
                "warningBalance=" + (amount == null ? "未配置（清除）" : amount.toPlainString()));
        return customer;
    }

    /** 状态流转：只允许 待激活→可用、可用→停用、停用→可用。 */
    @Transactional
    public Customer changeStatus(Long tenantId, Long customerId, Customer.Status target, String operator) {
        Customer customer = getCustomer(tenantId, customerId);
        Customer.Status current = customer.getStatus();
        boolean allowed = switch (current) {
            case PENDING_ACTIVATION -> target == Customer.Status.ACTIVE;
            case ACTIVE -> target == Customer.Status.DISABLED;
            case DISABLED -> target == Customer.Status.ACTIVE;
        };
        if (!allowed) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "客户状态不允许从 " + current + " 流转到 " + target);
        }
        customer.setStatus(target);
        customer.setUpdatedBy(operator);
        Customer saved = customerRepository.save(customer);
        auditService.record(tenantId, "EMPLOYEE", operator, "CUSTOMER_STATUS_CHANGED",
                "Customer", String.valueOf(customerId), current + " -> " + target);
        return saved;
    }

    @Transactional(readOnly = true)
    public Customer getCustomer(Long tenantId, Long customerId) {
        return customerRepository.findByTenantIdAndId(tenantId, customerId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId));
    }

    /** 业务列表：排除软删客户。 */
    @Transactional(readOnly = true)
    public List<Customer> listCustomers(Long tenantId) {
        return customerRepository.findByTenantIdAndDeletedFalse(tenantId);
    }

    /** 分页响应（契约 OMP v1.0.4）：items 为本页客户，total 为同口径总数（排除软删）。 */
    public record CustomerPage(List<Customer> items, long total, int page, int size) {
    }

    /**
     * 客户列表服务端分页（联调轮契约缺口补齐）：page 0 起、size 1~200，按 id 升序
     * （创建序）稳定翻页；总数与 {@link #listCustomers} 同口径。参数非法直接拒绝，
     * 不静默钳制——前端传错要能见错。
     */
    @Transactional(readOnly = true)
    public CustomerPage pageCustomers(Long tenantId, int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
        Page<Customer> result = customerRepository.findByTenantIdAndDeletedFalse(tenantId,
                PageRequest.of(page, size, Sort.by("id").ascending()));
        return new CustomerPage(result.getContent(), result.getTotalElements(), page, size);
    }

    /** WMS 客户筛选口径：默认隐藏停用客户（实测），勾选「展示停用」才包含；软删恒不展示。 */
    @Transactional(readOnly = true)
    public List<Customer> listForWms(Long tenantId, boolean includeDisabled) {
        if (includeDisabled) {
            return customerRepository.findByTenantIdAndDeletedFalse(tenantId);
        }
        return customerRepository.findByTenantIdAndDeletedFalseAndStatusNot(tenantId, Customer.Status.DISABLED);
    }
}
