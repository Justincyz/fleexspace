package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.InterceptionRequest;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.InterceptionService;
import com.fleexspace.outbound.service.OutboundExceptionService;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.WaveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十六轮·后端（backend/README §142）：截单中异常处置孤儿截单单——
 * RELEASE_AND_CANCEL 须同事务收口截单单；异常 OPEN 时确认截单须被拦。
 * TDD 先红后绿。
 */
class DeepSweep16OutboundTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private WaveService waveService;
    @Autowired
    private InterceptionService interceptionService;
    @Autowired
    private OutboundExceptionService exceptionService;
    @Autowired
    private OutboundOrderRepository orderRepository;

    private OutboundOrder inWaveOrder(WarehouseFixture fx, Customer customer, Product product) {
        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), 2))),
                customer.getAdminAccount(), OMS_OPERATOR);
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        return order;
    }

    @Test
    void releaseAndCancelClosesInterceptionRequest() {
        WarehouseFixture fx = newWarehouseFixture("W1601");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1601-A", "BC1601A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = inWaveOrder(fx, customer, product);

        InterceptionRequest request = interceptionService.requestInterception(
                TENANT, order.getId(), "客户取消", OMS_OPERATOR);
        waveService.markAbnormalInWave(TENANT, order.getId(), OPERATOR);
        OutboundException exception = exceptionService.confirmAbnormal(
                TENANT, order.getId(), "库位无货", OPERATOR);
        exceptionService.dispose(TENANT, exception.getId(),
                OutboundException.Disposition.RELEASE_AND_CANCEL, "释放取消", OPERATOR);

        assertTrue(interceptionService.wmsInterceptionQueue(TENANT, fx.warehouse().getId()).isEmpty(),
                "异常处置取消后截单队列不得残留孤儿截单单");
        assertEquals(InterceptionRequest.Status.CANCELLED,
                interceptionService.requestsOfOrder(TENANT, order.getId()).get(0).getStatus());
        assertEquals(OutboundOrder.InterceptionStatus.NONE,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow()
                        .getInterceptionStatus());
        assertEquals(request.getId(),
                interceptionService.requestsOfOrder(TENANT, order.getId()).get(0).getId());
    }

    @Test
    void confirmInterceptionBlockedWhileExceptionOpen() {
        WarehouseFixture fx = newWarehouseFixture("W1602");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1602-A", "BC1602A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");
        OutboundOrder order = inWaveOrder(fx, customer, product);

        InterceptionRequest request = interceptionService.requestInterception(
                TENANT, order.getId(), "客户取消", OMS_OPERATOR);
        waveService.markAbnormalInWave(TENANT, order.getId(), OPERATOR);
        exceptionService.confirmAbnormal(TENANT, order.getId(), "库位无货", OPERATOR);

        assertThrows(BizException.class,
                () -> interceptionService.confirmInterception(TENANT, request.getId(), OPERATOR),
                "异常单 OPEN 时确认截单会使异常单成孤儿，须先处置异常");
    }
}
