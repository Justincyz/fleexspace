package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.RelabelWorkRecord;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.RelabelWorkRecordRepository;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.service.RelabelWorkService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 换标作业记录落点（TC-WP07-013）：作业生命周期（建单 → 开始 → 拣货 → 完成）、
 * 建单守卫（清点前置 / 计划件数上限 / 同行唯一未完成作业 / 正品已处置禁建）、
 * 上架守卫（未完成作业挡正品上架）、实际件数口径（0 件核销不构成凭证）。
 */
class RelabelWorkChainTest extends AbstractInboundTest {

    @Autowired
    private ReturnService returnService;
    @Autowired
    private RelabelWorkService relabelWorkService;
    @Autowired
    private ReturnLineRepository returnLineRepository;
    @Autowired
    private RelabelWorkRecordRepository recordRepository;

    private ReturnOrder countedReturn(WarehouseFixture fx, Customer customer, Product product,
                                      int forecastQty, int goodQty, int defectiveQty) {
        ReturnOrder order = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.PLATFORM, customer.getId(), fx.warehouse().getId(), "RT-RLB",
                "RM-RLB-1", true,
                List.of(new ReturnService.LineSpec(product.getId(), forecastQty))), OMS_OPERATOR);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long line = lineId(order.getId());
        returnService.count(TENANT, order.getId(), line, goodQty, defectiveQty, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        return order;
    }

    private Long lineId(Long returnId) {
        return returnLineRepository.findByTenantIdAndReturnOrderId(TENANT, returnId).get(0).getId();
    }

    private RelabelWorkRecord createRecord(Long orderId, Long lineId, int plannedQty) {
        return relabelWorkService.create(TENANT, new RelabelWorkService.CreateCommand(
                orderId, lineId, plannedQty, "B0-NEW-FNSKU", "B0-NEW-FNSKU-BC"), OPERATOR);
    }

    // ---------------------------------------------------------------- 生命周期

    @Test
    void lifecycle_pendingToPickProcessingCompleted_withTaskDocNo() {
        WarehouseFixture fx = newWarehouseFixture("WR01");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RLB-1");
        ReturnOrder order = countedReturn(fx, customer, product, 6, 6, 0);

        RelabelWorkRecord record = createRecord(order.getId(), lineId(order.getId()), 6);
        final Long recordId = record.getId();
        assertEquals(RelabelWorkRecord.Status.PENDING, record.getStatus());
        assertTrue(record.getDocNo().startsWith("FRST"), "任务号为 FRST 前缀（UI 界面记录拣货页形态）");
        assertEquals(8 + 4, record.getDocNo().length());
        assertEquals("B0-NEW-FNSKU", record.getNewFnsku());
        assertEquals(0, record.getCompletedQty());

        // 状态机不可跳步：PENDING 不可直接拣货/完成
        assertThrows(BizException.class, () -> relabelWorkService.pick(TENANT, recordId, OPERATOR));
        assertThrows(BizException.class, () -> relabelWorkService.complete(TENANT, recordId, 6, OPERATOR));

        record = relabelWorkService.start(TENANT, recordId, OPERATOR);
        assertEquals(RelabelWorkRecord.Status.TO_PICK, record.getStatus());
        record = relabelWorkService.pick(TENANT, recordId, OPERATOR);
        assertEquals(RelabelWorkRecord.Status.PROCESSING, record.getStatus());

        // 实际件数越界（超计划）拦截
        BizException ex = assertThrows(BizException.class,
                () -> relabelWorkService.complete(TENANT, recordId, 7, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());

        record = relabelWorkService.complete(TENANT, recordId, 4, OPERATOR);
        assertEquals(RelabelWorkRecord.Status.COMPLETED, record.getStatus());
        assertEquals(4, record.getCompletedQty());
        assertEquals(4, relabelWorkService.actualRelabeledQty(TENANT, order.getId()));
    }

    // ---------------------------------------------------------------- 建单守卫

    @Test
    void createGuards_countedFirst_qtyCap_singleOpen_perLine() {
        WarehouseFixture fx = newWarehouseFixture("WR02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RLB-2");

        // 未清点完成的退件单不可建单
        ReturnOrder fresh = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.BUYER, customer.getId(), fx.warehouse().getId(), "RT-RLB-2",
                null, false, List.of(new ReturnService.LineSpec(product.getId(), 5))), OMS_OPERATOR);
        BizException ex = assertThrows(BizException.class,
                () -> createRecord(fresh.getId(), lineId(fresh.getId()), 1));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());

        ReturnOrder order = countedReturn(fx, customer, product, 6, 4, 2);
        Long line = lineId(order.getId());

        // 计划件数不得超过清点正品数（次品不计入换标对象）
        ex = assertThrows(BizException.class, () -> createRecord(order.getId(), line, 5));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        ex = assertThrows(BizException.class, () -> createRecord(order.getId(), line, 0));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());

        // 同行第二张未完成作业被拒
        createRecord(order.getId(), line, 4);
        ex = assertThrows(BizException.class, () -> createRecord(order.getId(), line, 1));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());
    }

    // ---------------------------------------------------------------- 上架守卫与出清

    @Test
    void openRecordBlocksGoodPutaway_completedRecordReleases() {
        WarehouseFixture fx = newWarehouseFixture("WR03");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RLB-3");
        ReturnOrder order = countedReturn(fx, customer, product, 6, 6, 0);
        Long line = lineId(order.getId());

        RelabelWorkRecord record = createRecord(order.getId(), line, 6);
        assertTrue(relabelWorkService.hasOpenRecordForLine(TENANT, line));
        BizException ex = assertThrows(BizException.class, () -> returnService.processGoodPart(
                TENANT, order.getId(), line, fx.positiveLocation().getId(), OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());

        relabelWorkService.start(TENANT, record.getId(), OPERATOR);
        relabelWorkService.pick(TENANT, record.getId(), OPERATOR);
        relabelWorkService.complete(TENANT, record.getId(), 6, OPERATOR);
        assertFalse(relabelWorkService.hasOpenRecordForLine(TENANT, line));

        ReturnOrder done = returnService.processGoodPart(
                TENANT, order.getId(), line, fx.positiveLocation().getId(), OPERATOR);
        assertEquals(ReturnOrder.Status.PROCESSED, done.getStatus());

        // 正品已处置后不得再建换标作业
        ex = assertThrows(BizException.class, () -> createRecord(order.getId(), line, 1));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());
    }

    // ---------------------------------------------------------------- 实际件数口径

    @Test
    void zeroCompletionIsWriteOff_notBillingEvidence() {
        WarehouseFixture fx = newWarehouseFixture("WR04");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RLB-4");
        ReturnOrder order = countedReturn(fx, customer, product, 3, 3, 0);
        Long line = lineId(order.getId());

        RelabelWorkRecord record = createRecord(order.getId(), line, 3);
        relabelWorkService.start(TENANT, record.getId(), OPERATOR);
        relabelWorkService.pick(TENANT, record.getId(), OPERATOR);
        relabelWorkService.complete(TENANT, record.getId(), 0, OPERATOR);

        // 0 件核销：记录已完成（出清成立）但实际换标件数为 0（不构成计费凭证）
        assertEquals(0, relabelWorkService.actualRelabeledQty(TENANT, order.getId()));
        assertEquals(1, recordRepository.findByTenantIdAndReturnOrderIdOrderByIdAsc(TENANT, order.getId()).size());
        // 守卫已解除，正品可正常上架
        ReturnOrder done = returnService.processGoodPart(
                TENANT, order.getId(), line, fx.positiveLocation().getId(), OPERATOR);
        assertEquals(ReturnOrder.Status.PROCESSED, done.getStatus());
    }

    // ---------------------------------------------------------------- 队列查询

    @Test
    void warehouseQueue_filtersByStatus() {
        WarehouseFixture fx = newWarehouseFixture("WR05");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-RLB-5");
        ReturnOrder order = countedReturn(fx, customer, product, 2, 2, 0);
        RelabelWorkRecord record = createRecord(order.getId(), lineId(order.getId()), 2);

        assertEquals(1, relabelWorkService.listForWarehouse(TENANT, fx.warehouse().getId(), null).size());
        assertEquals(1, relabelWorkService.listForWarehouse(
                TENANT, fx.warehouse().getId(), RelabelWorkRecord.Status.PENDING).size());
        assertEquals(0, relabelWorkService.listForWarehouse(
                TENANT, fx.warehouse().getId(), RelabelWorkRecord.Status.COMPLETED).size());
        assertEquals(record.getId(),
                relabelWorkService.listForReturnOrder(TENANT, order.getId()).get(0).getId());
    }
}
