package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.service.TransshipmentGuardService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.TransshipmentLine;
import com.fleexspace.outbound.domain.TransshipmentOrder;
import com.fleexspace.outbound.service.TransshipmentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 转运全链：TC-WP05-013（未收齐禁止关单）/ 014（部分收货约束 + 按行出库 + 留痕）/
 * 012（计费基数留痕，金额属 WP-07 部分覆盖）+ FBA 附件守卫（WP-04 接续）。
 */
class TransshipmentChainTest extends AbstractOutboundTest {

    @Autowired
    private TransshipmentService transshipmentService;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private TransshipmentService.CreateTransshipmentCommand cmd(Customer customer, WarehouseFixture fx,
                                                                List<TransshipmentService.LineSpec> lines) {
        return new TransshipmentService.CreateTransshipmentCommand(
                customer.getId(), fx.warehouse().getId(),
                TransshipmentGuardService.DestinationType.OTHER, 0, lines);
    }

    // ---------------------------------------------------------------- TC-WP05-013

    @Test
    void tc013_partialReceiptBlocksShipment_unreceivedBoxKeepsReceivingEntry() {
        WarehouseFixture fx = newWarehouseFixture("W561");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU561-A", "BC561A", null, null, null, null);
        TransshipmentOrder order = transshipmentService.createOrder(TENANT, cmd(customer, fx,
                List.of(new TransshipmentService.LineSpec(product.getId(),
                        List.of(new BigDecimal("1.814"), new BigDecimal("27.216"))))), OMS_OPERATOR);
        TransshipmentLine line = transshipmentService.lines(TENANT, order.getId()).get(0);

        // 只收 1/2 箱 → 部分收货；此时出库被拒，单据保持待收（不关单）
        transshipmentService.receiveBoxes(TENANT, line.getId(), 1, OPERATOR);
        assertEquals(TransshipmentOrder.Status.PARTIALLY_RECEIVED,
                transshipmentService.getOrder(TENANT, order.getId()).getStatus());
        BizException ex = assertThrows(BizException.class,
                () -> transshipmentService.shipLine(TENANT, line.getId(), 0, OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());
        assertTrue(ex.getMessage().contains("未收齐禁止出库关单"));
        assertEquals(TransshipmentOrder.Status.PARTIALLY_RECEIVED,
                transshipmentService.getOrder(TENANT, order.getId()).getStatus());
        // 拦截留痕存在（独立事务，不随拦截回滚消失）
        assertTrue(transshipmentService.traces(TENANT, order.getId()).stream()
                .anyMatch(t -> t.getAction().equals("SHIP_BLOCKED")));

        // 未收箱的收货入口仍有效：补收第 2 箱 → 收齐 → 出库关单
        transshipmentService.receiveBoxes(TENANT, line.getId(), 1, OPERATOR);
        assertEquals(TransshipmentOrder.Status.RECEIVED,
                transshipmentService.getOrder(TENANT, order.getId()).getStatus());
        transshipmentService.shipLine(TENANT, line.getId(), 0, OPERATOR);
        assertEquals(TransshipmentOrder.Status.SHIPPED,
                transshipmentService.getOrder(TENANT, order.getId()).getStatus());
    }

    // ---------------------------------------------------------------- TC-WP05-014

    @Test
    void tc014_receiveAtLeastOneBox_lineByLineShipment_partialThenFull_noFeeDocuments() {
        WarehouseFixture fx = newWarehouseFixture("W562");
        Customer customer = newCustomer();
        Product p1 = newProduct(customer, "SKU562-A", "BC562A", null, null, null, null);
        Product p2 = newProduct(customer, "SKU562-B", "BC562B", null, null, null, null);
        TransshipmentOrder order = transshipmentService.createOrder(TENANT, cmd(customer, fx, List.of(
                new TransshipmentService.LineSpec(p1.getId(), List.of(new BigDecimal("2"))),
                new TransshipmentService.LineSpec(p2.getId(), List.of(new BigDecimal("3"))))), OMS_OPERATOR);
        List<TransshipmentLine> lines = transshipmentService.lines(TENANT, order.getId());
        TransshipmentLine line1 = lines.get(0);
        TransshipmentLine line2 = lines.get(1);

        // 收货行实收 ≥1：提交 0 箱被拒
        BizException ex = assertThrows(BizException.class,
                () -> transshipmentService.receiveBoxes(TENANT, line1.getId(), 0, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());

        // 逐行收齐后按行出库 → 部分转运；剩余行继续出库 → 已转运关单
        transshipmentService.receiveBoxes(TENANT, line1.getId(), 1, OPERATOR);
        transshipmentService.receiveBoxes(TENANT, line2.getId(), 1, OPERATOR);
        assertEquals(TransshipmentOrder.Status.RECEIVED,
                transshipmentService.getOrder(TENANT, order.getId()).getStatus());
        transshipmentService.shipLine(TENANT, line1.getId(), 0, OPERATOR);
        assertEquals(TransshipmentOrder.Status.PARTIALLY_SHIPPED,
                transshipmentService.getOrder(TENANT, order.getId()).getStatus());
        transshipmentService.shipLine(TENANT, line2.getId(), 0, OPERATOR);
        assertEquals(TransshipmentOrder.Status.SHIPPED,
                transshipmentService.getOrder(TENANT, order.getId()).getStatus());

        // 全程零费用单（规格 §5.5），但流程留痕齐全
        assertEquals(0, feeDocumentRepository.count());
        assertTrue(transshipmentService.traces(TENANT, order.getId()).stream()
                .anyMatch(t -> t.getAction().equals("SHIP_LINE")));
    }

    // ---------------------------------------------------------------- TC-WP05-012（基数留痕部分）

    @Test
    void tc012_shipmentRecordsFeeBasisWithActualRelabelQty() {
        WarehouseFixture fx = newWarehouseFixture("W563");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU563-A", "BC563A", null, null, null, null);
        // 2 箱（4lb / 60lb 的 kg 基数），实际换标 4 件（整单 6 件中的 4 件）
        TransshipmentOrder order = transshipmentService.createOrder(TENANT, cmd(customer, fx,
                List.of(new TransshipmentService.LineSpec(product.getId(),
                        List.of(new BigDecimal("1.814"), new BigDecimal("27.216"))))), OMS_OPERATOR);
        TransshipmentLine line = transshipmentService.lines(TENANT, order.getId()).get(0);
        transshipmentService.receiveBoxes(TENANT, line.getId(), 2, OPERATOR);
        transshipmentService.shipLine(TENANT, line.getId(), 4, OPERATOR);

        TransshipmentLine shipped = transshipmentService.lines(TENANT, order.getId()).get(0);
        assertEquals(TransshipmentLine.Status.SHIPPED, shipped.getStatus());
        assertEquals(4, shipped.getRelabelQty());
        // 计费留痕含逐箱重量基数与实际换标件数（金额构成 1.5+2.5 拣货档 + 散箱 4 属 WP-07 计算）
        assertTrue(shipped.getFeeTraceNote().contains("1.814"));
        assertTrue(shipped.getFeeTraceNote().contains("27.216"));
        assertTrue(shipped.getFeeTraceNote().contains("实际换标件数=4"));
        assertEquals(0, feeDocumentRepository.count());
    }

    // ---------------------------------------------------------------- FBA 附件守卫

    @Test
    void fbaDestinationWithoutAttachmentRejectedUpFront() {
        WarehouseFixture fx = newWarehouseFixture("W564");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU564-A", "BC564A", null, null, null, null);
        BizException ex = assertThrows(BizException.class, () -> transshipmentService.createOrder(TENANT,
                new TransshipmentService.CreateTransshipmentCommand(customer.getId(), fx.warehouse().getId(),
                        TransshipmentGuardService.DestinationType.FBA, 0,
                        List.of(new TransshipmentService.LineSpec(product.getId(),
                                List.of(new BigDecimal("2"))))), OMS_OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("附件"));
    }
}
