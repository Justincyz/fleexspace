package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * OMS：产品库存报表页（/report/stock 的服务端落点）。
 *
 * <p>TC-WP01-005 / 规格 §8.2：菜单隐藏 ≠ 权限——无「产品库存」菜单的账号直链访问本接口，
 * 服务端必须拦截（403 FORBIDDEN），不得仅靠前端不展示菜单。领星原行为是直链可达（缺陷 #16），
 * 复刻在此做服务端校验：账号角色菜单权限须含权限树「仓储服务 / 产品库存」节点（或其任一子节点）。
 *
 * <p>骨架期以 account 参数标识当前账号（与 OmsProfileController 同口径）；
 * 正式鉴权接入后改为从会话令牌取账号，校验逻辑不变。
 */
@RestController
@RequestMapping("/api/oms/report")
public class OmsReportController {

    private final OmsAccountService accountService;
    private final OmsRoleService roleService;
    private final PermissionCatalog permissionCatalog;

    public OmsReportController(OmsAccountService accountService,
                               OmsRoleService roleService,
                               PermissionCatalog permissionCatalog) {
        this.accountService = accountService;
        this.roleService = roleService;
        this.permissionCatalog = permissionCatalog;
    }

    @GetMapping("/stock")
    public ApiResponse<Map<String, Object>> stock(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestParam String account) {
        OmsAccount acc = accountService.getAccount(tenantId, account);
        assertHasStockMenu(tenantId, acc);
        return ApiResponse.ok(Map.of(
                "account", acc.getAccount(),
                "customerId", acc.getCustomerId(),
                "report", "stock"));
    }

    /** 服务端权限校验：管理员直通；子账号查其角色菜单权限是否含产品库存节点/子节点。 */
    private void assertHasStockMenu(Long tenantId, OmsAccount acc) {
        if (acc.getType() == OmsAccount.Type.ADMIN) {
            return;
        }
        PermissionCatalog.Node stockNode = permissionCatalog.findByPath(
                PermissionCatalog.Tree.OMS, "仓储服务", "产品库存");
        boolean allowed = false;
        if (acc.getOmsRoleId() != null && stockNode != null) {
            OmsRole role = roleService.getRole(tenantId, acc.getOmsRoleId());
            for (String granted : role.getMenuPermissions()) {
                if (granted.equals(stockNode.code())
                        || permissionCatalog.descendants(stockNode.code()).stream()
                                .anyMatch(d -> d.code().equals(granted))
                        || isAncestorOf(granted, stockNode.code())) {
                    allowed = true;
                    break;
                }
            }
        }
        if (!allowed) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权限：当前账号无产品库存菜单");
        }
    }

    /** 选中的是产品库存的祖先节点（如「仓储服务」）时，级联口径下同样放行。 */
    private boolean isAncestorOf(String grantedCode, String nodeCode) {
        PermissionCatalog.Node granted = permissionCatalog.node(grantedCode);
        if (granted == null) {
            return false;
        }
        return permissionCatalog.descendants(grantedCode).stream()
                .anyMatch(d -> d.code().equals(nodeCode));
    }
}
