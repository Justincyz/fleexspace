package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.InboundBox;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.domain.RelabelWorkRecord;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ClaimOrderRepository;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.InboundBoxRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.service.ClaimService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inbound.service.RelabelWorkService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖十六轮·后端（backend/README §142）：§141 登记项逐项评估——补收在主上架
 * 完成前双重计费、分箱收货箱唛幂等、认领失效日校验与同跟踪号活跃单查重、
 * 换标累计超清点。TDD 先红后绿。
 */
class DeepSweep16InboundTest extends AbstractInboundTest {

    @Autowired
    private InboundService inboundService;
    @Autowired
    private PutawayService putawayService;
    @Autowired
    private ClaimService claimService;
    @Autowired
    private ReturnService returnService;
    @Autowired
    private RelabelWorkService relabelWorkService;
    @Autowired
    private InboundLineRepository lineRepository;
    @Autowired
    private InboundBoxRepository boxRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private ClaimOrderRepository claimRepository;
    @Autowired
    private ReturnLineRepository returnLineRepository;

    private InboundOrder submittedOrder(WarehouseFixture fx, Customer customer, Product product,
                                        int forecastQty, String trackingNo) {
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                trackingNo, fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), forecastQty))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        return order;
    }

    private Long lineId(Long orderId) {
        return lineRepository.findByTenantIdAndInboundOrderId(TENANT, orderId).get(0).getId();
    }

    private void completePutaway(WarehouseFixture fx, PutawayOrder po, int qty) {
        var line = putawayService.listLines(TENANT, po.getId()).get(0);
        putawayService.completeLine(TENANT, po.getId(), line.getId(),
                fx.positiveLocation().getId(), qty, OPERATOR);
    }

    @Test
    void topupBeforeMainPutawayDoneDoesNotDoubleCharge() {
        WarehouseFixture fx = newWarehouseFixture("W1601");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1601-1");
        InboundOrder order = submittedOrder(fx, customer, product, 5, "TRK1601");

        inboundService.receive(TENANT, new InboundService.ReceiveCommand(
                order.getId(), List.of(new InboundService.ReceiveLine(lineId(order.getId()), 3)), false),
                OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);
        PutawayOrder main = putawayService.listPutawayOrders(TENANT, order.getId()).get(0);

        // 主上架未完成时补收 2 并完成补收上架（补充单按 2 计 1.0000）
        PutawayOrder topup = inboundService.receiveTopup(TENANT, order.getId(), lineId(order.getId()), 2,
                OPERATOR);
        completePutaway(fx, topup, 2);
        // 再完成主上架：主单基数须为 3（实收 5 − 补收 2），合计 5 件 2.5000，不得双收补收量
        completePutaway(fx, main, 3);

        BigDecimal total = feeDocumentRepository.findAll().stream()
                .filter(d -> d.getSourceId().equals(order.getId()))
                .map(d -> d.getTotalAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, new BigDecimal("2.5000").compareTo(total),
                "主单+补充单计费基数合计须等于实收 5 件");
    }

    @Test
    void duplicateBoxMarkReceiveIsIdempotent() {
        WarehouseFixture fx = newWarehouseFixture("W1602");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1602-1");
        InboundOrder order = submittedOrder(fx, customer, product, 20, "TRK1602");

        InboundBox first = inboundService.receiveBox(TENANT, order.getId(), "BOX1602",
                product.getId(), 10, false, OPERATOR);
        InboundBox again = inboundService.receiveBox(TENANT, order.getId(), "BOX1602",
                product.getId(), 10, false, OPERATOR);
        assertEquals(first.getId(), again.getId(), "同箱唛同参数重复提交须幂等返回既有箱行");
        assertEquals(1, boxRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId()).size());
        assertEquals(10, lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId())
                .get(0).getReceivedQty(), "重复提交不得重复增实收");

        // 同箱唛不同件数 = 冲突明示
        assertThrows(BizException.class, () -> inboundService.receiveBox(TENANT, order.getId(),
                "BOX1602", product.getId(), 5, false, OPERATOR));
    }

    @Test
    void claimExpiryValidatedAndDuplicateTrackingBlocked() {
        WarehouseFixture fx = newWarehouseFixture("W1603");
        Customer customer = newCustomer();
        LocalDate laToday = LocalDate.now(ZoneId.of("America/Los_Angeles"));

        // 过去失效日 / 超 +30 天失效日均拒绝（系统固定口径的上限）
        assertThrows(BizException.class, () -> claimService.createClaim(TENANT,
                new ClaimService.CreateClaimCommand(fx.warehouse().getId(), "CLM1603-A",
                        ClaimOrder.OperationType.DIRECT_CREATE, customer.getId(),
                        fx.virtualLocation().getId(), null, List.of(), laToday.minusDays(1)), OPERATOR));
        assertThrows(BizException.class, () -> claimService.createClaim(TENANT,
                new ClaimService.CreateClaimCommand(fx.warehouse().getId(), "CLM1603-B",
                        ClaimOrder.OperationType.DIRECT_CREATE, customer.getId(),
                        fx.virtualLocation().getId(), null, List.of(), laToday.plusDays(31)), OPERATOR));

        ClaimOrder claim = claimService.createClaim(TENANT, new ClaimService.CreateClaimCommand(
                fx.warehouse().getId(), "CLM1603-C", ClaimOrder.OperationType.DIRECT_CREATE,
                customer.getId(), fx.virtualLocation().getId(), null, List.of(), null), OPERATOR);
        // 同仓同跟踪号（含大小写/空格变体）活跃单重复建单被拦
        assertThrows(BizException.class, () -> claimService.createClaim(TENANT,
                new ClaimService.CreateClaimCommand(fx.warehouse().getId(), " clm1603-c ",
                        ClaimOrder.OperationType.DIRECT_CREATE, customer.getId(),
                        fx.virtualLocation().getId(), null, List.of(), null), OPERATOR));

        // 已过失效日（任务未跑）不可认领
        ClaimOrder stored = claimRepository.findByTenantIdAndId(TENANT, claim.getId()).orElseThrow();
        stored.setExpiryDate(laToday.minusDays(1));
        claimRepository.save(stored);
        assertThrows(BizException.class,
                () -> claimService.claim(TENANT, claim.getId(), customer.getId(), OMS_OPERATOR));
    }

    @Test
    void relabelCumulativeCannotExceedCountedGood() {
        WarehouseFixture fx = newWarehouseFixture("W1604");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1604-1");
        ReturnOrder order = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.PLATFORM, customer.getId(), fx.warehouse().getId(), "RT1604",
                "RM1604", true, List.of(new ReturnService.LineSpec(product.getId(), 6))), OMS_OPERATOR);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long line = returnLineRepository.findByTenantIdAndReturnOrderId(TENANT, order.getId())
                .get(0).getId();
        returnService.count(TENANT, order.getId(), line, 6, 0, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);

        RelabelWorkRecord first = relabelWorkService.create(TENANT,
                new RelabelWorkService.CreateCommand(order.getId(), line, 4, "B01604", "B01604BC"),
                OPERATOR);
        relabelWorkService.start(TENANT, first.getId(), OPERATOR);
        relabelWorkService.pick(TENANT, first.getId(), OPERATOR);
        relabelWorkService.complete(TENANT, first.getId(), 4, OPERATOR);

        // 累计 4 + 计划 3 = 7 > 清点正品 6，拒绝；计划 2 放行
        assertThrows(BizException.class, () -> relabelWorkService.create(TENANT,
                new RelabelWorkService.CreateCommand(order.getId(), line, 3, "B01604", "B01604BC"),
                OPERATOR));
        RelabelWorkRecord second = relabelWorkService.create(TENANT,
                new RelabelWorkService.CreateCommand(order.getId(), line, 2, "B01604", "B01604BC"),
                OPERATOR);
        relabelWorkService.start(TENANT, second.getId(), OPERATOR);
        relabelWorkService.pick(TENANT, second.getId(), OPERATOR);
        relabelWorkService.complete(TENANT, second.getId(), 2, OPERATOR);
        assertEquals(6, relabelWorkService.actualRelabeledQty(TENANT, order.getId()));
        // 累计已达清点数，再建任意计划均拒绝
        assertThrows(BizException.class, () -> relabelWorkService.create(TENANT,
                new RelabelWorkService.CreateCommand(order.getId(), line, 1, "B01604", "B01604BC"),
                OPERATOR));
    }
}
