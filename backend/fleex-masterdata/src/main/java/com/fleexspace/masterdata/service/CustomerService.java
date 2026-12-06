package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;

/**
 * 客户（WP-02）。
 * 创建：系统生成客户代码 + 同步创建 OMS 管理员账号，初始状态 = 待激活。
 * 状态机：待激活 → 可用；可用 → 停用；停用 → 可用。其余流转一律拒绝。
 * WMS 口径：客户筛选默认隐藏停用客户（实测），includeDisabled=true 才展示。
 */
@Service
public class CustomerService {

    private final CustomerRepository customerRepository;
    private final CodeGenerator codeGenerator;
    private final OmsAccountService omsAccountService;
    private final AuditService auditService;

    public CustomerService(CustomerRepository customerRepository,
                           CodeGenerator codeGenerator,
                           OmsAccountService omsAccountService,
                           AuditService auditService) {
        this.customerRepository = customerRepository;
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
            customer.setUsableWarehouseIds(cmd.usableWarehouseIds());
        }
        customer.setContactEmail(cmd.contactEmail());
        customer.setContactPhone(cmd.contactPhone());
        customer.setStatus(Customer.Status.PENDING_ACTIVATION);
        customer.setCreatedBy(operator);
        Customer saved = customerRepository.save(customer);

        // 创建客户即生成 OMS 管理员账号（领星实测口径；系统产品 ceshi 不复刻，规格 §4.1）
        omsAccountService.createAdminAccount(tenantId, saved.getId(), cmd.adminAccount(),
                cmd.adminRawPassword(), cmd.adminEmail(), cmd.adminPhone());

        auditService.record(tenantId, "EMPLOYEE", operator, "CUSTOMER_CREATED",
                "Customer", String.valueOf(saved.getId()), "code=" + code);
        return saved;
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

    @Transactional(readOnly = true)
    public List<Customer> listCustomers(Long tenantId) {
        return customerRepository.findByTenantId(tenantId);
    }

    /** WMS 客户筛选口径：默认隐藏停用客户（实测），勾选「展示停用」才包含。 */
    @Transactional(readOnly = true)
    public List<Customer> listForWms(Long tenantId, boolean includeDisabled) {
        if (includeDisabled) {
            return customerRepository.findByTenantId(tenantId);
        }
        return customerRepository.findByTenantIdAndStatusNot(tenantId, Customer.Status.DISABLED);
    }
}
