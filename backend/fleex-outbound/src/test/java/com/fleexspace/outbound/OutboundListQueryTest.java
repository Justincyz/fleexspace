package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 联调轮契约缺口补齐·服务层：OMS 出库单列表（客户维度，契约 OMS v1.0.2；v1.0.19 起
 * 回视图行 OmsOrderListView{order, waveCode}，波次回填的 REST 级钉在 fleex-app
 * WaveCodeViewTest）与 WMS 出库单列表（按仓台账，契约 WMS v1.0.3）的范围与筛选口径。
 * 对应 frontend/README §16.3 缺口 2 / 缺口 3。
 * 状态为直写状态位造景：本类验的是列表的范围/筛选语义，状态机流转由主链测试钉死。
 */
class OutboundListQueryTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private OutboundOrderRepository orderRepository;

    private OutboundOrder newDraft(Customer customer, WarehouseFixture fx, Product product) {
        return outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90001", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), 1))),
                customer.getAdminAccount(), OMS_OPERATOR);
    }

    private OutboundOrder forceStatus(OutboundOrder order, OutboundOrder.OmsStatus oms,
                                      OutboundOrder.WmsStatus wms) {
        order.setOmsStatus(oms);
        order.setWmsStatus(wms);
        return orderRepository.save(order);
    }

    // ---------------------------------------------------------- OMS 列表（缺口 2）

    @Test
    void omsList_scopedToAccountCustomer_withStatusFilter() {
        WarehouseFixture fx = newWarehouseFixture("LQW1");
        Customer custA = newCustomer();
        Customer custB = newCustomer();
        Product prodA = newProduct(custA, "LQ-A-001", "LQ-A-001", "10", "8", "5", "0.5");
        Product prodB = newProduct(custB, "LQ-B-001", "LQ-B-001", "10", "8", "5", "0.5");

        OutboundOrder a1 = newDraft(custA, fx, prodA);
        OutboundOrder a2 = forceStatus(newDraft(custA, fx, prodA),
                OutboundOrder.OmsStatus.SHIPPED, OutboundOrder.WmsStatus.SHIPPED);
        newDraft(custB, fx, prodB);

        // 无筛选：只见本客户 2 单，他客户单不串入（v1.0.19 起回视图行：单头在 order 内，
        // 未入波次 waveCode 恒 null）
        List<OutboundService.OmsOrderListView> all = outboundService.listOmsOrders(TENANT, custA.getAdminAccount(), null);
        assertEquals(2, all.size());
        assertTrue(all.stream().allMatch(v -> v.order().getCustomerId().equals(custA.getId())));
        assertTrue(all.stream().allMatch(v -> v.waveCode() == null));

        // 状态筛选：SHIPPED 只回 a2，PENDING_SUBMIT 只回 a1
        List<OutboundService.OmsOrderListView> shipped = outboundService.listOmsOrders(
                TENANT, custA.getAdminAccount(), OutboundOrder.OmsStatus.SHIPPED);
        assertEquals(1, shipped.size());
        assertEquals(a2.getId(), shipped.get(0).order().getId());
        List<OutboundService.OmsOrderListView> pending = outboundService.listOmsOrders(
                TENANT, custA.getAdminAccount(), OutboundOrder.OmsStatus.PENDING_SUBMIT);
        assertEquals(1, pending.size());
        assertEquals(a1.getId(), pending.get(0).order().getId());

        // 另一客户账号：只见自己的 1 单
        List<OutboundService.OmsOrderListView> bAll = outboundService.listOmsOrders(TENANT, custB.getAdminAccount(), null);
        assertEquals(1, bAll.size());
        assertEquals(custB.getId(), bAll.get(0).order().getCustomerId());
    }

    @Test
    void omsList_unknownAccount_rejected() {
        BizException ex = assertThrows(BizException.class,
                () -> outboundService.listOmsOrders(TENANT, "no-such-account", null));
        assertEquals(ErrorCode.ACCOUNT_NOT_FOUND, ex.errorCode());
    }

    // ---------------------------------------------------------- WMS 列表（缺口 3）

    @Test
    void wmsList_byWarehouse_withStatusFilter_andQueueExcludesShipped() {
        WarehouseFixture fx1 = newWarehouseFixture("LQW2");
        WarehouseFixture fx2 = newWarehouseFixture("LQW3");
        Customer cust = newCustomer();
        Product prod = newProduct(cust, "LQ-C-001", "LQ-C-001", "10", "8", "5", "0.5");

        OutboundOrder pending = forceStatus(newDraft(cust, fx1, prod),
                OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING, OutboundOrder.WmsStatus.PENDING);
        OutboundOrder shipped = forceStatus(newDraft(cust, fx1, prod),
                OutboundOrder.OmsStatus.SHIPPED, OutboundOrder.WmsStatus.SHIPPED);
        forceStatus(newDraft(cust, fx2, prod),
                OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING, OutboundOrder.WmsStatus.PENDING);

        // 无筛选：本仓全量台账 2 单（在途 + 已出库），他仓不串入
        List<OutboundService.WmsOrderView> all = outboundService.listWmsOrders(
                TENANT, fx1.warehouse().getId(), null);
        assertEquals(2, all.size());

        // 已出库页签口径：status=SHIPPED 只回已出库单，视图与队列同构（附停用标记位）
        List<OutboundService.WmsOrderView> shippedList = outboundService.listWmsOrders(
                TENANT, fx1.warehouse().getId(), OutboundOrder.WmsStatus.SHIPPED);
        assertEquals(1, shippedList.size());
        assertEquals(shipped.getId(), shippedList.get(0).order().getId());
        assertEquals(false, shippedList.get(0).customerDisabled());

        // 在途筛选只回待处理单
        List<OutboundService.WmsOrderView> pendingList = outboundService.listWmsOrders(
                TENANT, fx1.warehouse().getId(), OutboundOrder.WmsStatus.PENDING);
        assertEquals(1, pendingList.size());
        assertEquals(pending.getId(), pendingList.get(0).order().getId());

        // 语义分工锚：已出库单不进 processing-queue（队列只含在途工作集）
        List<OutboundService.WmsOrderView> queue = outboundService.wmsProcessingQueue(
                TENANT, fx1.warehouse().getId());
        assertTrue(queue.stream().anyMatch(v -> v.order().getId().equals(pending.getId())));
        assertTrue(queue.stream().noneMatch(v -> v.order().getId().equals(shipped.getId())));
    }
}
