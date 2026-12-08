package com.fleexspace.inbound;

import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.inbound.service.ExceptionParcelService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * D-20-01 修复 + O-20-01 落点口径收口（QA 第 20 轮登记，退回 Backend）：
 * 契约标 nullable 的字段省略时建单不得回 500——认领 operationType 服务层默认
 * DIRECT_CREATE、入库 arrivalType 服务层默认 CARTON（既有缺省到仓方式）；
 * 认领单未带暂存库位时创建即默认落异常区虚拟库位；入库差异行来源单无暂存库位时
 * 异常队列呈现回落异常区虚拟库位——队列行落点不得为空（异常必有落点）。
 */
class NullableDefaultsInboundTest extends AbstractInboundTest {

    @Autowired
    private ClaimService claimService;
    @Autowired
    private InboundService inboundService;
    @Autowired
    private ExceptionParcelService exceptionService;
    @Autowired
    private InboundLineRepository lineRepository;

    // ---------------------------------------------------------------- D-20-01 两端点

    @Test
    void claimOmittingOperationTypeDefaultsToDirectCreate() {
        WarehouseFixture fx = newWarehouseFixture("WD01");
        ClaimOrder claim = claimService.createClaim(TENANT, new ClaimService.CreateClaimCommand(
                fx.warehouse().getId(), "D2001-TRK-1", null,
                null, fx.positiveLocation().getId(), null, List.of(), null), OPERATOR);
        assertEquals(ClaimOrder.OperationType.DIRECT_CREATE, claim.getOperationType());
        assertEquals(ClaimOrder.Status.PENDING_CLAIM, claim.getStatus());
    }

    @Test
    void inboundOmittingArrivalTypeDefaultsToCarton() {
        WarehouseFixture fx = newWarehouseFixture("WD02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-D2001-1");
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), null,
                "D2001-TRK-2", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), 3))), OMS_OPERATOR);
        assertEquals(InboundOrder.ArrivalType.CARTON, order.getArrivalType());
    }

    // ---------------------------------------------------------------- O-20-01 落点收口

    @Test
    void claimOmittingStagingLocationLandsOnVirtualLocationAtCreation() {
        WarehouseFixture fx = newWarehouseFixture("WD03");
        ClaimOrder claim = claimService.createClaim(TENANT, new ClaimService.CreateClaimCommand(
                fx.warehouse().getId(), "D2001-TRK-3", ClaimOrder.OperationType.DIRECT_CREATE,
                null, null, null, List.of(), null), OPERATOR);
        // 创建即落点：暂存库位 = 本仓异常区虚拟库位（持久化口径，非仅呈现）
        assertEquals(fx.virtualLocation().getId(), claim.getStagingLocationId());

        // 队列行同源：CLAIM_ORDER 行落点为虚拟库位且编码非空
        ExceptionParcelService.QueueItem row = exceptionService
                .listQueue(TENANT, fx.warehouse().getId(), null, null).stream()
                .filter(i -> i.source() == ExceptionParcelService.Source.CLAIM_ORDER
                        && i.sourceId().equals(claim.getId()))
                .findFirst().orElseThrow();
        assertEquals(fx.virtualLocation().getId(), row.locationId());
        assertEquals("Virtual_Location", row.locationCode());
    }

    @Test
    void discrepancyQueueRowFallsBackToVirtualLocationWhenSourceOrderHasNoStaging() {
        WarehouseFixture fx = newWarehouseFixture("WD04");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-D2001-4");
        // 来源入库单未带暂存库位（arrivalType 一并省略，兼验默认 CARTON 不挡收货链）
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), null,
                "D2001-TRK-4", null,
                List.of(new InboundService.LineSpec(product.getId(), 3))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        Long lineId = lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId()).get(0).getId();
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(
                order.getId(), List.of(new InboundService.ReceiveLine(lineId, 2)), false), OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);

        // 少收差异行：来源单无暂存库位 → 队列呈现回落异常区虚拟库位，落点不得为空
        ExceptionParcelService.QueueItem row = exceptionService
                .listQueue(TENANT, fx.warehouse().getId(), null, null).stream()
                .filter(i -> i.source() == ExceptionParcelService.Source.INBOUND_DISCREPANCY)
                .findFirst().orElseThrow();
        assertNotNull(row.locationId());
        assertEquals(fx.virtualLocation().getId(), row.locationId());
        assertEquals("Virtual_Location", row.locationCode());
    }
}
