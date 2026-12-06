package com.fleexspace.outbound;

import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundExceptionService;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.outbound.service.WaveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 停用客户在途单口径（规格 §8.3 复核 F12 / §10.1；用例 TC-WP06-010/011）：
 * 停用不冻结 WMS 在途作业（定论），但复刻禁止领星的「无声照常」——
 * 在途单在 WMS 处理队列与单据视图全程携带显式「客户已停用」标记，作业照常推进；
 * 异常单跨停用→恢复周期不丢失，OMP 可取消且不新增费用。
 */
class DisabledCustomerTest extends AbstractOutboundTest {

    private static final String OMP_OPERATOR = "omp-admin";

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private WaveService waveService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private OutboundExceptionService exceptionService;
    @Autowired
    private CustomerService customerService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private OutboundOrder submittedOrder(Customer customer, WarehouseFixture fx, Product product,
                                         int qty, String zip) {
        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", zip, "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), qty))),
                customer.getAdminAccount(), OMS_OPERATOR);
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        return order;
    }

    // ---------------------------------------------------------------- TC-WP06-010 停用标记 + 作业继续

    @Test
    void tc010_disabledCustomer_inFlightOrder_markedVisibly_workContinues() {
        WarehouseFixture fx = newWarehouseFixture("W616");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU616-A", "BC616A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 3);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = submittedOrder(customer, fx, product, 1, "90210");
        var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        // 在途（待复核）时客户被停用
        customerService.changeStatus(TENANT, customer.getId(), Customer.Status.DISABLED, OMP_OPERATOR);

        // 标记显式可见：单据视图 + WMS 处理队列都带停用标记（不得无声照常）
        OutboundService.WmsOrderView view = outboundService.getWmsView(TENANT, order.getId());
        assertTrue(view.customerDisabled());
        assertNotNull(view.disabledNotice());
        assertTrue(view.disabledNotice().contains("停用"));
        List<OutboundService.WmsOrderView> queue = outboundService.wmsProcessingQueue(
                TENANT, fx.warehouse().getId());
        assertEquals(1, queue.size());
        assertTrue(queue.get(0).customerDisabled());

        // 不冻结：复核 → 打包 → 出库照常完成（§8.3 定论），状态推进不受停用影响
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.pack(TENANT, order.getId(), List.of(new OutboundService.ParcelSpec(
                new BigDecimal("0.5"), new BigDecimal("10"), new BigDecimal("8"),
                new BigDecimal("5"), "TRK616")), OPERATOR);
        outboundService.completeOutbound(TENANT, order.getId(), OPERATOR);
        assertEquals(OutboundOrder.OmsStatus.SHIPPED,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getOmsStatus());

        // 恢复启用后标记消失
        customerService.changeStatus(TENANT, customer.getId(), Customer.Status.ACTIVE, OMP_OPERATOR);
        OutboundOrder other = submittedOrder(customer, fx, product, 1, "90210");
        OutboundService.WmsOrderView view2 = outboundService.getWmsView(TENANT, other.getId());
        assertFalse(view2.customerDisabled());
        assertNull(view2.disabledNotice());
    }

    // ---------------------------------------------------------------- TC-WP06-011 异常单跨停用周期 OMP 取消

    @Test
    void tc011_exceptionSurvivesDisableEnableCycle_ompCancel_noNewFees() {
        WarehouseFixture fx = newWarehouseFixture("W617");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU617-A", "BC617A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 4);
        newCoverage("USPS", "90000", "99999", "70");
        // 未分区 → OMS 异常单
        OutboundOrder order = submittedOrder(customer, fx, product, 1, "60601");
        assertEquals(OutboundOrder.OmsStatus.ABNORMAL,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getOmsStatus());
        assertEquals(1, outboundService.omsExceptionQueue(TENANT, customer.getId()).size());

        // 停用 → 恢复：异常单仍在异常队列（不丢失、不自动关闭）
        customerService.changeStatus(TENANT, customer.getId(), Customer.Status.DISABLED, OMP_OPERATOR);
        customerService.changeStatus(TENANT, customer.getId(), Customer.Status.ACTIVE, OMP_OPERATOR);
        List<OutboundException> queue = outboundService.omsExceptionQueue(TENANT, customer.getId());
        assertEquals(1, queue.size());
        assertEquals(OutboundException.Status.OPEN, queue.get(0).getStatus());

        // OMP 取消异常单：异常集合减少、无新增费用
        exceptionService.dispose(TENANT, queue.get(0).getId(),
                OutboundException.Disposition.RELEASE_AND_CANCEL, "OMP 监管取消", OMP_OPERATOR);
        assertTrue(outboundService.omsExceptionQueue(TENANT, customer.getId()).isEmpty());
        assertEquals(OutboundOrder.OmsStatus.CANCELLED,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getOmsStatus());
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId()).isEmpty());
    }
}
