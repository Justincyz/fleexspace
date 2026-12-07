package com.fleexspace.outbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * OMS 下单权限守卫（TC-WP01-006 / 决策 D0004 = F13-A：子账号能否下单取决于子账号权限，随角色走）：
 * 子账号角色须含权限树「仓储服务 / 小包出库单」节点或其子孙（含「创建」「提交」按钮），
 * 否则服务端直接拒绝——菜单隐藏不算数（规格 §8.2 / §10.2 #16），本守卫是三路被拒中的服务端一路。
 * 客户管理员账号直通（与 OmsReportController 口径一致）。
 */
@Service
public class OmsOutboundAccessGuard {

    private final OmsAccountService accountService;
    private final OmsRoleService roleService;
    private final PermissionCatalog permissionCatalog;

    public OmsOutboundAccessGuard(OmsAccountService accountService,
                                  OmsRoleService roleService,
                                  PermissionCatalog permissionCatalog) {
        this.accountService = accountService;
        this.roleService = roleService;
        this.permissionCatalog = permissionCatalog;
    }

    /**
     * 只读解析账号 → 归属客户（不校验下单权限）：OMS 列表类读端点以账号定客户维度，
     * 客户只能见自己的单——范围由账号归属决定，不接受客户端自报 customerId 扩权。
     * 账号不存在抛 ACCOUNT_NOT_FOUND（OmsAccountService.getAccount 口径）。
     */
    @Transactional(readOnly = true)
    public OmsAccount resolveAccount(Long tenantId, String account) {
        return accountService.getAccount(tenantId, account);
    }

    /** 校验账号可下单并返回账号（供调用方核对账号归属客户）。 */
    @Transactional(readOnly = true)
    public OmsAccount assertCanPlaceOrder(Long tenantId, String account) {
        OmsAccount acc = accountService.getAccount(tenantId, account);
        if (acc.getType() == OmsAccount.Type.ADMIN) {
            return acc;
        }
        PermissionCatalog.Node packetNode = permissionCatalog.findByPath(
                PermissionCatalog.Tree.OMS, "仓储服务", "小包出库单");
        boolean allowed = false;
        if (acc.getOmsRoleId() != null && packetNode != null) {
            OmsRole role = roleService.getRole(tenantId, acc.getOmsRoleId());
            for (String granted : role.getMenuPermissions()) {
                if (granted.equals(packetNode.code())
                        || permissionCatalog.descendants(packetNode.code()).stream()
                                .anyMatch(d -> d.code().equals(granted))
                        || isAncestorOf(granted, packetNode.code())) {
                    allowed = true;
                    break;
                }
            }
        }
        if (!allowed) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "无权限：当前账号角色无「小包出库单」下单权限");
        }
        return acc;
    }

    private boolean isAncestorOf(String grantedCode, String nodeCode) {
        PermissionCatalog.Node granted = permissionCatalog.node(grantedCode);
        if (granted == null) {
            return false;
        }
        return permissionCatalog.descendants(grantedCode).stream()
                .anyMatch(d -> d.code().equals(nodeCode));
    }
}
