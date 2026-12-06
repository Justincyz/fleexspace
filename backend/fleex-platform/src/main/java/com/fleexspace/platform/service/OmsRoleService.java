package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.repo.OmsRoleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.Set;

/** OMS 客户内角色（规格 §4.1）：客户内独立的角色/子账号体系，菜单权限归角色。 */
@Service
public class OmsRoleService {

    private final OmsRoleRepository repository;
    private final AuditService auditService;

    public OmsRoleService(OmsRoleRepository repository, AuditService auditService) {
        this.repository = repository;
        this.auditService = auditService;
    }

    @Transactional
    public OmsRole createRole(Long tenantId, Long customerId, String name,
                              Set<String> menuPermissions, String operator) {
        if (repository.existsByTenantIdAndCustomerIdAndName(tenantId, customerId, name)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "角色名在该客户内已存在: " + name);
        }
        OmsRole role = new OmsRole();
        role.setTenantId(tenantId);
        role.setCustomerId(customerId);
        role.setName(name);
        if (menuPermissions != null) {
            // 防御性拷贝：不可变集合落实体集合字段会在 merge 时炸（同 EmployeeService 口径）
            role.setMenuPermissions(new HashSet<>(menuPermissions));
        }
        OmsRole saved = repository.save(role);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "OMS_ROLE_CREATED",
                "OmsRole", String.valueOf(saved.getId()), "customerId=" + customerId);
        return saved;
    }

    @Transactional(readOnly = true)
    public OmsRole getRole(Long tenantId, Long roleId) {
        return repository.findById(roleId)
                .filter(r -> r.getTenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "角色不存在: " + roleId));
    }
}
