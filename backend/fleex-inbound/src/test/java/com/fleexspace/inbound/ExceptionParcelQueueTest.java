package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.domain.ExceptionParcelAction;
import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.ClaimOrderRepository;
import com.fleexspace.inbound.repo.ExceptionParcelRepository;
import com.fleexspace.inbound.repo.InboundDiscrepancyRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.service.ExceptionParcelService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WMS 异常件处理后端包（规格 §10.1「异常件（破损/缺货）」行）：
 * 队列三来源汇集口径与筛选、现场异常件处理闭环（移入异常区/转认领/确认处置/
 * 销毁二次确认+审批）、状态机拦截（非法迁移、无去向关闭、销毁直关）、全程留痕。
 */
class ExceptionParcelQueueTest extends AbstractInboundTest {

    @Autowired
    private ExceptionParcelService exceptionService;
    @Autowired
    private ExceptionParcelRepository parcelRepository;
    @Autowired
    private ClaimOrderRepository claimRepository;
    @Autowired
    private InboundDiscrepancyRepository discrepancyRepository;
    @Autowired
    private InboundOrderRepository inboundOrderRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

    private ExceptionParcel registerDamaged(WarehouseFixture fx, Customer customer, Product product,
                                            int qty, String trackingNo) {
        return exceptionService.register(TENANT, new ExceptionParcelService.RegisterCommand(
                fx.warehouse().getId(), ExceptionParcel.Type.DAMAGED, trackingNo,
                customer == null ? null : customer.getId(), product == null ? null : product.getId(),
                qty, fx.positiveLocation().getId(), null, "外箱破损"), OPERATOR);
    }

    private int defectiveTotal(Customer customer, WarehouseFixture fx, Product product) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(TENANT, customer.getId(),
                        fx.warehouse().getId(), product.getId()).stream()
                .filter(r -> r.getQuality() == Inventory.Quality.DEFECTIVE)
                .mapToInt(Inventory::getQtyTotal).sum();
    }

    // ---------------------------------------------------------------- 登记与落点

    @Test
    void registerRequiresLocationAndPositiveQty() {
        WarehouseFixture fx = newWarehouseFixture("WE01");
        // 无落点登记被拦（异常必有落点）
        BizException noLocation = assertThrows(BizException.class, () ->
                exceptionService.register(TENANT, new ExceptionParcelService.RegisterCommand(
                        fx.warehouse().getId(), ExceptionParcel.Type.DAMAGED, "T-NOLOC",
                        null, null, 1, null, null, null), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, noLocation.errorCode());
        // 件数非正被拦
        BizException badQty = assertThrows(BizException.class, () ->
                exceptionService.register(TENANT, new ExceptionParcelService.RegisterCommand(
                        fx.warehouse().getId(), ExceptionParcel.Type.SHORTAGE, "T-ZERO",
                        null, null, 0, fx.positiveLocation().getId(), null, null), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, badQty.errorCode());
        // 他仓库位被拦
        WarehouseFixture other = newWarehouseFixture("WE02");
        BizException crossWarehouse = assertThrows(BizException.class, () ->
                exceptionService.register(TENANT, new ExceptionParcelService.RegisterCommand(
                        fx.warehouse().getId(), ExceptionParcel.Type.DAMAGED, "T-XWH",
                        null, null, 1, other.positiveLocation().getId(), null, null), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, crossWarehouse.errorCode());

        ExceptionParcel parcel = registerDamaged(fx, null, null, 2, "T-OK");
        assertEquals(ExceptionParcel.Status.PENDING, parcel.getStatus());
        assertTrue(parcel.getDocNo().startsWith("EX"));
        assertEquals(fx.positiveLocation().getId(), parcel.getLocationId());
        // 登记即留痕
        List<ExceptionParcelAction> actions = exceptionService.listActions(TENANT, parcel.getId());
        assertEquals(1, actions.size());
        assertEquals(ExceptionParcelAction.Action.REGISTER, actions.get(0).getAction());
        assertEquals(OPERATOR, actions.get(0).getCreatedBy());
    }

    // ---------------------------------------------------------------- 队列汇集

    @Test
    void queueAggregatesSiteParcelsClaimsAndDiscrepancies() {
        WarehouseFixture fx = newWarehouseFixture("WE03");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-EXC-03");

        ExceptionParcel parcel = registerDamaged(fx, customer, product, 1, "T-DMG-03");

        ClaimOrder claim = new ClaimOrder();
        claim.setTenantId(TENANT);
        claim.setDocNo("IC-EXC-03");
        claim.setWarehouseId(fx.warehouse().getId());
        claim.setTrackingNo("T-UNCLAIMED-03");
        claim.setOperationType(ClaimOrder.OperationType.DIRECT_CREATE);
        claim.setStagingLocationId(fx.virtualLocation().getId());
        claim.setExpiryDate(LocalDate.now().plusDays(30));
        claim.setStatus(ClaimOrder.Status.PENDING_CLAIM);
        claimRepository.save(claim);

        InboundOrder order = new InboundOrder();
        order.setTenantId(TENANT);
        order.setDocNo("IB-EXC-03");
        order.setCustomerId(customer.getId());
        order.setWarehouseId(fx.warehouse().getId());
        order.setArrivalType(InboundOrder.ArrivalType.EXPRESS_PARCEL);
        order.setTrackingNo("T-INB-03");
        order.setStagingLocationId(fx.positiveLocation().getId());
        order.setStatus(InboundOrder.Status.RECEIVED);
        order.setHasAbnormal(true);
        inboundOrderRepository.save(order);

        InboundDiscrepancy discrepancy = new InboundDiscrepancy();
        discrepancy.setTenantId(TENANT);
        discrepancy.setInboundOrderId(order.getId());
        discrepancy.setInboundLineId(999001L);
        discrepancy.setCustomerId(customer.getId());
        discrepancy.setWarehouseId(fx.warehouse().getId());
        discrepancy.setType(InboundDiscrepancy.Type.SHORTAGE);
        discrepancy.setForecastQty(5);
        discrepancy.setReceivedQty(3);
        discrepancy.setDiffQty(2);
        discrepancy.setStatus(InboundDiscrepancy.Status.PENDING_CONFIRM);
        discrepancyRepository.save(discrepancy);

        List<ExceptionParcelService.QueueItem> open = exceptionService.listQueue(
                TENANT, fx.warehouse().getId(), null, ExceptionParcelService.QueueStatus.OPEN);
        assertEquals(3, open.size(), "三来源各一行汇集进 OPEN 队列");

        ExceptionParcelService.QueueItem siteRow = open.stream()
                .filter(i -> i.source() == ExceptionParcelService.Source.SITE_PARCEL).findFirst().orElseThrow();
        assertEquals(parcel.getId(), siteRow.sourceId());
        assertEquals(ExceptionParcelService.QueueType.DAMAGED, siteRow.type());
        assertEquals("WMS_EXCEPTION", siteRow.queue());
        assertEquals(fx.positiveLocation().getId(), siteRow.locationId());
        assertEquals(fx.positiveLocation().getCode(), siteRow.locationCode());
        assertNotNull(siteRow.registeredAt());

        ExceptionParcelService.QueueItem claimRow = open.stream()
                .filter(i -> i.source() == ExceptionParcelService.Source.CLAIM_ORDER).findFirst().orElseThrow();
        assertEquals(ExceptionParcelService.QueueType.UNCLAIMED, claimRow.type());
        assertEquals("CLAIM", claimRow.queue());
        assertEquals(fx.virtualLocation().getId(), claimRow.locationId());
        assertEquals("IC-EXC-03", claimRow.refDocNo());

        ExceptionParcelService.QueueItem discrepancyRow = open.stream()
                .filter(i -> i.source() == ExceptionParcelService.Source.INBOUND_DISCREPANCY)
                .findFirst().orElseThrow();
        assertEquals(ExceptionParcelService.QueueType.SHORTAGE, discrepancyRow.type());
        assertEquals("DISCREPANCY_CONFIRM", discrepancyRow.queue());
        assertEquals(2, discrepancyRow.qty(), "差异行件数 = 差异件数");
        assertEquals("IB-EXC-03", discrepancyRow.refDocNo());
        assertEquals(fx.positiveLocation().getId(), discrepancyRow.locationId(),
                "差异件落点 = 来源入库单收货暂存库位");

        // 类型筛选跨来源命中：SHORTAGE 只命中差异行（现场件为 DAMAGED）
        List<ExceptionParcelService.QueueItem> shortages = exceptionService.listQueue(
                TENANT, fx.warehouse().getId(), ExceptionParcelService.QueueType.SHORTAGE, null);
        assertEquals(1, shortages.size());
        assertEquals(ExceptionParcelService.Source.INBOUND_DISCREPANCY, shortages.get(0).source());

        // 跨仓隔离：另一仓队列为空
        WarehouseFixture other = newWarehouseFixture("WE04");
        assertTrue(exceptionService.listQueue(TENANT, other.warehouse().getId(), null, null).isEmpty());
    }

    // ---------------------------------------------------------------- 移入异常区

    @Test
    void moveToAbnormalZoneUpdatesLocationAndRejectsRepeat() {
        WarehouseFixture fx = newWarehouseFixture("WE05");
        ExceptionParcel parcel = registerDamaged(fx, null, null, 1, "T-MOVE-05");

        ExceptionParcel moved = exceptionService.moveToAbnormalZone(TENANT, parcel.getId(), "移入异常区", OPERATOR);
        assertEquals(fx.virtualLocation().getId(), moved.getLocationId());
        assertEquals(ExceptionParcel.Status.PENDING, moved.getStatus(), "移位不是出清，仍待处理");

        BizException repeat = assertThrows(BizException.class, () ->
                exceptionService.moveToAbnormalZone(TENANT, parcel.getId(), null, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, repeat.errorCode());

        List<ExceptionParcelAction> actions = exceptionService.listActions(TENANT, parcel.getId());
        assertEquals(2, actions.size());
        assertEquals(ExceptionParcelAction.Action.MOVE_TO_ABNORMAL_ZONE, actions.get(1).getAction());
        assertTrue(actions.get(1).getDetail().contains(String.valueOf(fx.virtualLocation().getId())));
    }

    // ---------------------------------------------------------------- 转认领

    @Test
    void convertToClaimClosesWithClaimDocNoAsDestination() {
        WarehouseFixture fx = newWarehouseFixture("WE06");
        ExceptionParcel parcel = registerDamaged(fx, null, null, 1, "T-UNKNOWN-06");

        ExceptionParcel closed = exceptionService.convertToClaim(TENANT, parcel.getId(), "无主件转认领", OPERATOR);
        assertEquals(ExceptionParcel.Status.CLOSED, closed.getStatus());
        assertNotNull(closed.getConvertedClaimDocNo(), "关闭去向 = 生成的认领单号");
        assertNull(closed.getDisposition(), "转认领关闭不走处置枚举");
        assertNotNull(closed.getClosedAt());

        ClaimOrder claim = claimRepository.findByTenantIdAndStatus(TENANT, ClaimOrder.Status.PENDING_CLAIM)
                .stream().filter(c -> c.getDocNo().equals(closed.getConvertedClaimDocNo()))
                .findFirst().orElseThrow();
        assertEquals("T-UNKNOWN-06", claim.getTrackingNo());
        assertEquals(fx.positiveLocation().getId(), claim.getStagingLocationId(), "认领单落点承接异常件当前落点");

        // 已关闭件队列 OPEN 不再出现、CLOSED 可见
        assertTrue(exceptionService.listQueue(TENANT, fx.warehouse().getId(), null,
                ExceptionParcelService.QueueStatus.OPEN).stream()
                .noneMatch(i -> i.source() == ExceptionParcelService.Source.SITE_PARCEL
                        && i.sourceId().equals(parcel.getId())));
        assertTrue(exceptionService.listQueue(TENANT, fx.warehouse().getId(), null,
                ExceptionParcelService.QueueStatus.CLOSED).stream()
                .anyMatch(i -> i.sourceId().equals(parcel.getId())));

        // 无跟踪号不可转认领
        ExceptionParcel noTracking = exceptionService.register(TENANT,
                new ExceptionParcelService.RegisterCommand(fx.warehouse().getId(),
                        ExceptionParcel.Type.SHORTAGE, null, null, null, 1,
                        fx.positiveLocation().getId(), null, null), OPERATOR);
        BizException ex = assertThrows(BizException.class, () ->
                exceptionService.convertToClaim(TENANT, noTracking.getId(), null, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
    }

    // ---------------------------------------------------------------- 确认处置

    @Test
    void confirmDispositionToDefectiveBooksDefectiveInventory() {
        WarehouseFixture fx = newWarehouseFixture("WE07");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-EXC-07");
        ExceptionParcel parcel = registerDamaged(fx, customer, product, 3, "T-DMG-07");

        ExceptionParcel closed = exceptionService.confirmDisposition(TENANT, parcel.getId(),
                ExceptionParcel.Disposition.TO_DEFECTIVE, fx.defectiveLocation().getId(), "外箱破损转次品", OPERATOR);
        assertEquals(ExceptionParcel.Status.CLOSED, closed.getStatus());
        assertEquals(ExceptionParcel.Disposition.TO_DEFECTIVE, closed.getDisposition());
        assertEquals(fx.defectiveLocation().getId(), closed.getDefectiveLocationId());
        assertEquals(3, defectiveTotal(customer, fx, product), "次品库存按件数入账次品区库位");

        // 落点非次品区被拦（另登记一件验证）
        ExceptionParcel parcel2 = registerDamaged(fx, customer, product, 1, "T-DMG-07B");
        BizException wrongZone = assertThrows(BizException.class, () ->
                exceptionService.confirmDisposition(TENANT, parcel2.getId(),
                        ExceptionParcel.Disposition.TO_DEFECTIVE, fx.positiveLocation().getId(), null, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, wrongZone.errorCode());
        assertEquals(3, defectiveTotal(customer, fx, product), "被拦后不重复入账");
    }

    @Test
    void confirmDispositionReturnedAndRestoredCloseWithDestination() {
        WarehouseFixture fx = newWarehouseFixture("WE08");
        ExceptionParcel returned = registerDamaged(fx, null, null, 1, "T-RET-08");
        ExceptionParcel closedReturned = exceptionService.confirmDisposition(TENANT, returned.getId(),
                ExceptionParcel.Disposition.RETURNED, null, "退回寄件人", OPERATOR);
        assertEquals(ExceptionParcel.Disposition.RETURNED, closedReturned.getDisposition());
        assertNotNull(closedReturned.getClosedAt());

        ExceptionParcel restored = registerDamaged(fx, null, null, 1, "T-RST-08");
        ExceptionParcel closedRestored = exceptionService.confirmDisposition(TENANT, restored.getId(),
                ExceptionParcel.Disposition.RESTORED, null, "复核无碍，移除异常恢复", OPERATOR);
        assertEquals(ExceptionParcel.Disposition.RESTORED, closedRestored.getDisposition());

        List<ExceptionParcelAction> actions = exceptionService.listActions(TENANT, returned.getId());
        assertEquals(ExceptionParcelAction.Action.CONFIRM_DISPOSITION,
                actions.get(actions.size() - 1).getAction());
        assertTrue(actions.get(actions.size() - 1).getDetail().contains("RETURNED"));
    }

    @Test
    void closeWithoutDestinationAndDestructionShortcutAreRejected() {
        WarehouseFixture fx = newWarehouseFixture("WE09");
        ExceptionParcel parcel = registerDamaged(fx, null, null, 1, "T-GUARD-09");

        // 无去向关闭（disposition = null）被拦——服务层无无落点关闭入口
        BizException noDestination = assertThrows(BizException.class, () ->
                exceptionService.confirmDisposition(TENANT, parcel.getId(), null, null, null, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, noDestination.errorCode());

        // 销毁走确认处置直关被拦（须二次确认 + 审批）
        BizException shortcut = assertThrows(BizException.class, () ->
                exceptionService.confirmDisposition(TENANT, parcel.getId(),
                        ExceptionParcel.Disposition.DESTRUCTION, null, null, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, shortcut.errorCode());

        assertEquals(ExceptionParcel.Status.PENDING,
                parcelRepository.findByTenantIdAndId(TENANT, parcel.getId()).orElseThrow().getStatus(),
                "两次拦截后异常件仍在队列待处理");
    }

    // ---------------------------------------------------------------- 销毁闭环

    @Test
    void destructionRequiresConfirmationAndApproval() {
        WarehouseFixture fx = newWarehouseFixture("WE10");
        ExceptionParcel parcel = registerDamaged(fx, null, null, 1, "T-DST-10");

        // 未二次确认被拦
        BizException unconfirmed = assertThrows(BizException.class, () ->
                exceptionService.requestDestruction(TENANT, parcel.getId(), false, null, OPERATOR));
        assertEquals(ErrorCode.DESTRUCTION_APPROVAL_REQUIRED, unconfirmed.errorCode());

        // 审批先行（未申请）被拦
        BizException earlyApprove = assertThrows(BizException.class, () ->
                exceptionService.approveDestruction(TENANT, parcel.getId(), null, OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, earlyApprove.errorCode());

        ExceptionParcel pending = exceptionService.requestDestruction(TENANT, parcel.getId(), true, "申请销毁", OPERATOR);
        assertEquals(ExceptionParcel.Status.DESTRUCTION_PENDING, pending.getStatus());

        // 待审批期间其他动作被拦
        BizException duringApproval = assertThrows(BizException.class, () ->
                exceptionService.moveToAbnormalZone(TENANT, parcel.getId(), null, OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, duringApproval.errorCode());

        // 驳回回待处理
        ExceptionParcel rejected = exceptionService.rejectDestruction(TENANT, parcel.getId(), "证据不足", OPERATOR);
        assertEquals(ExceptionParcel.Status.PENDING, rejected.getStatus());

        // 再次申请并审批通过 → 以销毁为去向关闭
        exceptionService.requestDestruction(TENANT, parcel.getId(), true, "再次申请", OPERATOR);
        ExceptionParcel destroyed = exceptionService.approveDestruction(TENANT, parcel.getId(), "同意销毁", OPERATOR);
        assertEquals(ExceptionParcel.Status.CLOSED, destroyed.getStatus());
        assertEquals(ExceptionParcel.Disposition.DESTRUCTION, destroyed.getDisposition());
        assertNotNull(destroyed.getClosedAt());

        List<ExceptionParcelAction> actions = exceptionService.listActions(TENANT, parcel.getId());
        assertEquals(List.of(ExceptionParcelAction.Action.REGISTER,
                        ExceptionParcelAction.Action.REQUEST_DESTRUCTION,
                        ExceptionParcelAction.Action.REJECT_DESTRUCTION,
                        ExceptionParcelAction.Action.REQUEST_DESTRUCTION,
                        ExceptionParcelAction.Action.APPROVE_DESTRUCTION),
                actions.stream().map(ExceptionParcelAction::getAction).toList(),
                "销毁全程留痕且顺序完整");
    }

    // ---------------------------------------------------------------- 非法迁移

    @Test
    void actionsOnClosedParcelAreRejected() {
        WarehouseFixture fx = newWarehouseFixture("WE11");
        ExceptionParcel parcel = registerDamaged(fx, null, null, 1, "T-CLOSED-11");
        exceptionService.confirmDisposition(TENANT, parcel.getId(),
                ExceptionParcel.Disposition.RESTORED, null, "恢复", OPERATOR);

        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, assertThrows(BizException.class, () ->
                exceptionService.moveToAbnormalZone(TENANT, parcel.getId(), null, OPERATOR)).errorCode());
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, assertThrows(BizException.class, () ->
                exceptionService.convertToClaim(TENANT, parcel.getId(), null, OPERATOR)).errorCode());
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, assertThrows(BizException.class, () ->
                exceptionService.confirmDisposition(TENANT, parcel.getId(),
                        ExceptionParcel.Disposition.RETURNED, null, null, OPERATOR)).errorCode());
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, assertThrows(BizException.class, () ->
                exceptionService.requestDestruction(TENANT, parcel.getId(), true, null, OPERATOR)).errorCode());
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, assertThrows(BizException.class, () ->
                exceptionService.approveDestruction(TENANT, parcel.getId(), null, OPERATOR)).errorCode());
    }
}
