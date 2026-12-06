package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.OmsRoleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * TC-WP01-006（本包关闭）：子账号下单三路被拒的服务端一路——
 * 无「小包出库单」权限的角色在建单接口被直接拒绝（F13-A / D0004：下单能力随角色走）；
 * 授予该节点（含级联）或管理员账号则放行。菜单/直链两路属前端与既有 OmsReportController 口径。
 */
class SubAccountOrderTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private OmsRoleService omsRoleService;
    @Autowired
    private PermissionCatalog permissionCatalog;

    private OutboundService.CreateOutboundCommand cmd(Customer customer, WarehouseFixture fx, Product product) {
        return new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), 1)));
    }

    @Test
    void tc006_subAccountWithoutOutboundPermissionRejectedByServer() {
        WarehouseFixture fx = newWarehouseFixture("W551");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU551-A", "BC551A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 3);

        // 角色只有「产品库存」菜单（无小包出库单）→ 建单被服务端拒绝
        String stockNode = permissionCatalog.findByPath(
                PermissionCatalog.Tree.OMS, "仓储服务", "产品库存").code();
        OmsRole viewerRole = omsRoleService.createRole(TENANT, customer.getId(), "只看库存角色",
                Set.of(stockNode), OMS_OPERATOR);
        omsAccountService.createSubAccount(TENANT, customer.getId(), "wp05sub-viewer",
                "Wp05Sub!2345", viewerRole.getId(), "v@example.com", "18900000001", true, null);
        BizException ex = assertThrows(BizException.class, () -> outboundService.createOrder(
                TENANT, cmd(customer, fx, product), "wp05sub-viewer", "wp05sub-viewer"));
        assertEquals(ErrorCode.FORBIDDEN, ex.errorCode());

        // 角色含「小包出库单」节点 → 放行（F13-A：随角色走）
        String packetNode = permissionCatalog.findByPath(
                PermissionCatalog.Tree.OMS, "仓储服务", "小包出库单").code();
        OmsRole orderRole = omsRoleService.createRole(TENANT, customer.getId(), "可下单角色",
                Set.of(packetNode), OMS_OPERATOR);
        omsAccountService.createSubAccount(TENANT, customer.getId(), "wp05sub-orderer",
                "Wp05Sub!2345", orderRole.getId(), "o@example.com", "18900000002", true, null);
        OutboundOrder bySub = outboundService.createOrder(
                TENANT, cmd(customer, fx, product), "wp05sub-orderer", "wp05sub-orderer");
        assertNotNull(bySub.getId());

        // 管理员账号直通
        OutboundOrder byAdmin = outboundService.createOrder(
                TENANT, cmd(customer, fx, product), customer.getAdminAccount(), OMS_OPERATOR);
        assertNotNull(byAdmin.getId());
    }
}
