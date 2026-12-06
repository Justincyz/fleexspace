package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.repo.TenantRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TenantService {

    private final TenantRepository repository;
    private final AuditService auditService;

    public TenantService(TenantRepository repository, AuditService auditService) {
        this.repository = repository;
        this.auditService = auditService;
    }

    @Transactional
    public Tenant createTenant(String code, String name, String customerCodePrefix) {
        if (repository.existsByCode(code)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "租户编码已存在: " + code);
        }
        Tenant tenant = new Tenant();
        tenant.setCode(code);
        tenant.setName(name);
        if (customerCodePrefix != null && !customerCodePrefix.isBlank()) {
            tenant.setCustomerCodePrefix(customerCodePrefix);
        }
        Tenant saved = repository.save(tenant);
        auditService.record(saved.getId(), "SYSTEM", null, "TENANT_CREATED",
                "Tenant", String.valueOf(saved.getId()), "code=" + code);
        return saved;
    }

    @Transactional(readOnly = true)
    public Tenant getTenant(Long tenantId) {
        return repository.findById(tenantId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "租户不存在: " + tenantId));
    }
}
