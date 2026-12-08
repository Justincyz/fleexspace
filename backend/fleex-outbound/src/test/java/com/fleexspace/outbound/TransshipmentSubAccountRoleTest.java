package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.service.TransshipmentGuardService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.TransshipmentOrder;
import com.fleexspace.outbound.service.TransshipmentService;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.OmsRoleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 转运建单子账号角色断言（D0004 = F13-A 在转运建单的销项，总控裁定与出库单同口径）：
 * 管理员直通；子账号角色须含 OMS 权限树「转运管理 / 转运单」的「新建」或「提交」节点，
 * 未持有在 createOrderForAccount 被服务端直接拒绝（FORBIDDEN + 既有文案风格）。
 * 与出库单的 SubAccountOrderTest（TC-WP01-006）同源同层。
 */
class TransshipmentSubAccountRoleTest extends AbstractOutboundTest {

    @Autowired
    private TransshipmentService transshipmentService;
    @Autowired
    private OmsRoleService omsRoleService;
    @Autowired
    private PermissionCatalog permissionCatalog;

    private TransshipmentService.CreateTransshipmentCommand cmd(Customer customer, WarehouseFixture fx,
                                                                  Product product) {
        return new TransshipmentService.CreateTransshipmentCommand(
                customer.getId(), fx.warehouse().getId(),
                TransshipmentGuardService.DestinationType.OTHER, 0,
                List.of(new TransshipmentService.LineSpec(product.getId(),
                        List.of(new BigDecimal("2")))));
    }

    private String nodeCode(String... path) {
        return permissionCatalog.findByPath(PermissionCatalog.Tree.OMS, path).code();
    }

    private void newSubAccount(Customer customer, String account, String roleName, Set<String> nodes) {
        OmsRole role = omsRoleService.createRole(TENANT, customer.getId(), roleName, nodes, OMS_OPERATOR);
        omsAccountService.createSubAccount(TENANT, customer.getId(), account,
                "Wp05Sub!2345", role.getId(), account + "@example.com", "18900000003", true, null);
    }

    @Test
    void adminAccountPassesThrough() {
        WarehouseFixture fx = newWarehouseFixture("W571");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU571-A", "BC571A", null, null, null, null);

        TransshipmentOrder order = transshipmentService.createOrderForAccount(
                TENANT, cmd(customer, fx, product), customer.getAdminAccount());
        assertNotNull(order.getId());
    }

    @Test
    void subAccountWithCreateOrSubmitNodeCanCreate() {
        WarehouseFixture fx = newWarehouseFixture("W572");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU572-A", "BC572A", null, null, null, null);

        // 角色含「转运单 > 新建」按钮节点 → 放行
        newSubAccount(customer, "ts-sub-creator", "转运可新建角色",
                Set.of(nodeCode("转运管理", "转运单", "新建")));
        TransshipmentOrder byCreator = transshipmentService.createOrderForAccount(
                TENANT, cmd(customer, fx, product), "ts-sub-creator");
        assertNotNull(byCreator.getId());

        // 角色含「转运单 > 提交」按钮节点 → 放行
        newSubAccount(customer, "ts-sub-submitter", "转运可提交角色",
                Set.of(nodeCode("转运管理", "转运单", "提交")));
        TransshipmentOrder bySubmitter = transshipmentService.createOrderForAccount(
                TENANT, cmd(customer, fx, product), "ts-sub-submitter");
        assertNotNull(bySubmitter.getId());

        // 角色含「转运单」二级节点本身 → 放行（与出库单断言同一命中口径）
        newSubAccount(customer, "ts-sub-menu", "转运菜单角色",
                Set.of(nodeCode("转运管理", "转运单")));
        TransshipmentOrder byMenu = transshipmentService.createOrderForAccount(
                TENANT, cmd(customer, fx, product), "ts-sub-menu");
        assertNotNull(byMenu.getId());
    }

    @Test
    void subAccountWithoutTransshipmentNodeRejected() {
        WarehouseFixture fx = newWarehouseFixture("W573");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU573-A", "BC573A", null, null, null, null);

        // 角色只有「产品库存」菜单（无转运管理任何节点）→ 建单被服务端拒绝
        newSubAccount(customer, "ts-sub-viewer", "只看库存角色-转运",
                Set.of(nodeCode("仓储服务", "产品库存")));
        BizException ex = assertThrows(BizException.class, () -> transshipmentService
                .createOrderForAccount(TENANT, cmd(customer, fx, product), "ts-sub-viewer"));
        assertEquals(ErrorCode.FORBIDDEN, ex.errorCode());
        assertTrue(ex.getMessage().contains("无权限：当前账号角色无「转运单」建单权限"));

        // 角色只有出库单权限（仓储服务子树）也不得建转运单——两棵子树互不串扰
        newSubAccount(customer, "ts-sub-outboundonly", "只可下出库单角色",
                Set.of(nodeCode("仓储服务", "小包出库单")));
        BizException ex2 = assertThrows(BizException.class, () -> transshipmentService
                .createOrderForAccount(TENANT, cmd(customer, fx, product), "ts-sub-outboundonly"));
        assertEquals(ErrorCode.FORBIDDEN, ex2.errorCode());
    }
}
