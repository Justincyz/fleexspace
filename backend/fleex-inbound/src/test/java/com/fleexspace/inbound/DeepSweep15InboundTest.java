package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.DestructionAudit;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖十五轮·后端（backend/README §141）：出入库状态机边界——收货同行重复条目
 * 累计超收校验、空收货拒绝、散件+分箱混收上架计划不丢量、退件销毁与次品处置互斥。
 * TDD 先红后绿。
 */
class DeepSweep15InboundTest extends AbstractInboundTest {

    @Autowired
    private InboundService inboundService;
    @Autowired
    private PutawayService putawayService;
    @Autowired
    private ReturnService returnService;
    @Autowired
    private DispositionStateService dispositionStateService;
    @Autowired
    private InboundOrderRepository orderRepository;
    @Autowired
    private InboundLineRepository lineRepository;
    @Autowired
    private ReturnLineRepository returnLineRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

    private InboundOrder submittedOrder(WarehouseFixture fx, Customer customer, Product product,
                                        int forecastQty, String trackingNo) {
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                trackingNo, fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), forecastQty))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        return orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
    }

    private Long lineId(Long orderId) {
        return lineRepository.findByTenantIdAndInboundOrderId(TENANT, orderId).get(0).getId();
    }

    @Test
    void duplicateReceiveLinesAccumulateForOverReceiptCheck() {
        WarehouseFixture fx = newWarehouseFixture("W1501");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1501-1");
        InboundOrder order = submittedOrder(fx, customer, product, 10, "TRK1501");
        Long line = lineId(order.getId());

        // 同一行两条各 10：累计 20 > 预报 10，超收开关关（默认）必须整单拒绝
        assertThrows(BizException.class, () -> inboundService.receive(TENANT,
                new InboundService.ReceiveCommand(order.getId(), List.of(
                        new InboundService.ReceiveLine(line, 10),
                        new InboundService.ReceiveLine(line, 10)), true), OPERATOR));
        assertEquals(0, lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId())
                .get(0).getReceivedQty(), "被拒收货不得部分落账");
    }

    @Test
    void emptyReceiveLinesRejected() {
        WarehouseFixture fx = newWarehouseFixture("W1502");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1502-1");
        InboundOrder order = submittedOrder(fx, customer, product, 5, "TRK1502");

        assertThrows(BizException.class, () -> inboundService.receive(TENANT,
                new InboundService.ReceiveCommand(order.getId(), List.of(), false), OPERATOR));
        assertEquals(InboundOrder.Status.SUBMITTED,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus(),
                "空收货不得把单据推进到收货中");
    }

    @Test
    void mixedScatterAndBoxReceivingPutawayPlanCoversAllReceived() {
        WarehouseFixture fx = newWarehouseFixture("W1503");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1503-1");
        InboundOrder order = submittedOrder(fx, customer, product, 10, "TRK1503");

        inboundService.receive(TENANT, new InboundService.ReceiveCommand(
                order.getId(), List.of(new InboundService.ReceiveLine(lineId(order.getId()), 5)), false),
                OPERATOR);
        inboundService.receiveBox(TENANT, order.getId(), "BOX1503", product.getId(), 5, false, OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);

        int planned = putawayService.listPutawayOrders(TENANT, order.getId()).stream()
                .flatMap(po -> putawayService.listLines(TENANT, po.getId()).stream())
                .mapToInt(l -> l.getPlannedQty()).sum();
        assertEquals(10, planned, "散件 5 + 分箱 5 的上架计划总量须等于实收总量");
    }

    @Test
    void pendingDestructionBlocksDefectiveDispositionAndApproveRechecks() {
        WarehouseFixture fx = newWarehouseFixture("W1504");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1504-1");
        ReturnOrder order = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.BUYER, customer.getId(), fx.warehouse().getId(), "RTK1504", null, false,
                List.of(new ReturnService.LineSpec(product.getId(), 5))), OMS_OPERATOR);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long line = returnLineRepository.findByTenantIdAndReturnOrderId(TENANT, order.getId()).get(0).getId();
        returnService.count(TENANT, order.getId(), line, 0, 5, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);

        DestructionAudit audit = returnService.requestDestruction(
                TENANT, order.getId(), line, fx.virtualLocation().getId(), true, OPERATOR);
        String state = dispositionStateService.list(TENANT).stream()
                .filter(s -> s.getCode().equals("DEFECTIVE_STOCK")).findFirst()
                .orElseGet(() -> dispositionStateService.create(TENANT, "DEFECTIVE_STOCK", "次品入库",
                        DispositionState.ActionType.PUTAWAY_DEFECTIVE, DispositionState.TargetPart.DEFECTIVE,
                        null, false, 10, OPERATOR)).getCode();

        // 待审批销毁期间不得再走次品处置（同一批次品只有一个落点）
        assertThrows(BizException.class, () -> returnService.processDefectivePart(
                TENANT, order.getId(), line, state, fx.defectiveLocation().getId(), null, OPERATOR));

        // 审批销毁正常执行，次品净额为 0，不留 phantom 库存
        returnService.approveDestruction(TENANT, audit.getId(), "omp-approver");
        int defective = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(TENANT, customer.getId(),
                        fx.warehouse().getId(), product.getId()).stream()
                .filter(r -> r.getQuality() == Inventory.Quality.DEFECTIVE)
                .mapToInt(Inventory::getQtyTotal).sum();
        assertEquals(0, defective);
    }
}
