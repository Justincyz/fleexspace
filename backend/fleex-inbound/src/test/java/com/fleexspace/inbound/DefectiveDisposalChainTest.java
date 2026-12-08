package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.DefectiveDisposal;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.DefectiveDisposalRepository;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.service.DefectiveDisposalService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 次品弃置单全链（D0010 两场景之弃置路径，已入次品区库存侧；TC-WP03-011 末腿的生产路径）：
 * 申请（二次确认）→ 审批 → 执行出仓（DEFECTIVE_DISPOSE 流水）+ 弃置费用单生成；
 * 未入账货物的弃置走既有销毁三段链不在本服务（见 ReturnChainTest 的销毁腿）。
 */
class DefectiveDisposalChainTest extends AbstractInboundTest {

    @Autowired
    private DefectiveDisposalService disposalService;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;
    @Autowired
    private DefectiveDisposalRepository disposalRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private Inventory defectiveRow(WarehouseFixture fx, Customer customer, Product product, int qty) {
        return inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.defectiveLocation().getId(),
                LocalDate.of(2026, 12, 1), null, Inventory.Quality.DEFECTIVE, qty, "RETURN", "RT-DSP"),
                OPERATOR);
    }

    /** 全链：申请 → 待审批（库存未动）→ 审批执行 → 出仓流水 + 费用单 + 留痕闭环。 */
    @Test
    void disposal_fullChain_requestApproveExecute() {
        WarehouseFixture fx = newWarehouseFixture("WD01");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-DSP-1");
        Inventory row = defectiveRow(fx, customer, product, 5);

        DefectiveDisposal disposal = disposalService.requestDisposal(TENANT, row.getId(), 2,
                "废弃物处理", "外箱破损污染", true, OPERATOR);
        assertEquals(DefectiveDisposal.Status.PENDING_APPROVAL, disposal.getStatus());
        assertTrue(disposal.getDocNo().startsWith("DSP"));
        assertEquals("废弃物处理", disposal.getDestination());
        // 待审批阶段库存未动（落点 = 待审批队列）
        assertEquals(5, inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow().getQtyTotal());

        DefectiveDisposal executed = disposalService.approveDisposal(TENANT, disposal.getId(), "approver01");
        assertEquals(DefectiveDisposal.Status.EXECUTED, executed.getStatus());
        assertEquals("approver01", executed.getApprover());
        assertNotNull(executed.getExecutedAt());
        assertNotNull(executed.getFeeDocNo(), "执行须生成弃置费用单并回填单号");

        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(3, after.getQtyTotal());
        assertEquals(3, after.getQtyAvailable());

        List<InventoryTransaction> txs = txRepository.findByTenantIdAndDocNo(TENANT, disposal.getDocNo());
        assertEquals(1, txs.size());
        assertEquals(InventoryTransaction.TxType.DEFECTIVE_DISPOSE, txs.get(0).getType());
        assertEquals(-2, txs.get(0).getDeltaTotal());

        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.DEFECTIVE_DISPOSAL, disposal.getId());
        assertEquals(1, docs.size());
        assertEquals(executed.getFeeDocNo(), docs.get(0).getDocNo());
        assertEquals(disposal.getDocNo(), docs.get(0).getSourceDocNo());

        // 重复审批拦截（已处理终态）
        BizException ex = assertThrows(BizException.class,
                () -> disposalService.approveDisposal(TENANT, disposal.getId(), "approver01"));
        assertTrue(ex.getMessage().contains("不可重复审批"));
    }

    /** 守卫全集：未确认 / 去向缺失 / 正品行 / 数量越界 / 行不存在，全部拦截且不落单。 */
    @Test
    void disposal_guards() {
        WarehouseFixture fx = newWarehouseFixture("WD02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-DSP-2");
        Inventory defRow = defectiveRow(fx, customer, product, 3);
        Inventory posRow = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.positiveLocation().getId(),
                LocalDate.of(2026, 12, 1), null, Inventory.Quality.POSITIVE, 3, "INBOUND", "IB-DSP"),
                OPERATOR);

        BizException unconfirmed = assertThrows(BizException.class, () -> disposalService.requestDisposal(
                TENANT, defRow.getId(), 1, "废弃物处理", null, false, OPERATOR));
        assertTrue(unconfirmed.getMessage().contains("二次确认"));

        BizException noDestination = assertThrows(BizException.class, () -> disposalService.requestDisposal(
                TENANT, defRow.getId(), 1, " ", null, true, OPERATOR));
        assertTrue(noDestination.getMessage().contains("去向"));

        BizException positive = assertThrows(BizException.class, () -> disposalService.requestDisposal(
                TENANT, posRow.getId(), 1, "废弃物处理", null, true, OPERATOR));
        assertTrue(positive.getMessage().contains("仅次品库存可弃置"));

        BizException overQty = assertThrows(BizException.class, () -> disposalService.requestDisposal(
                TENANT, defRow.getId(), 4, "废弃物处理", null, true, OPERATOR));
        assertTrue(overQty.getMessage().contains("可用库存不足"));

        BizException missing = assertThrows(BizException.class, () -> disposalService.requestDisposal(
                TENANT, 999_999L, 1, "废弃物处理", null, true, OPERATOR));
        assertTrue(missing.getMessage().contains("库存行不存在"));

        assertTrue(disposalRepository.findByTenantIdAndWarehouseIdOrderByIdDesc(
                TENANT, fx.warehouse().getId()).isEmpty(), "守卫拦截不得落单");
        assertEquals(3, inventoryRepository.findByTenantIdAndId(TENANT, defRow.getId()).orElseThrow().getQtyTotal());
    }

    /** 同行重复申请回既有待审批单（不重复建单）；驳回后库存不动且可重新申请。 */
    @Test
    void disposal_duplicateRequestAndReject() {
        WarehouseFixture fx = newWarehouseFixture("WD03");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-DSP-3");
        Inventory row = defectiveRow(fx, customer, product, 4);

        DefectiveDisposal first = disposalService.requestDisposal(TENANT, row.getId(), 2,
                "废弃物处理", null, true, OPERATOR);
        DefectiveDisposal again = disposalService.requestDisposal(TENANT, row.getId(), 3,
                "废弃物处理", null, true, OPERATOR);
        assertEquals(first.getId(), again.getId(), "同行已有待审批申请时回既有单");

        DefectiveDisposal rejected = disposalService.rejectDisposal(TENANT, first.getId(), "approver01");
        assertEquals(DefectiveDisposal.Status.REJECTED, rejected.getStatus());
        assertEquals(4, inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow().getQtyTotal());

        DefectiveDisposal reapplied = disposalService.requestDisposal(TENANT, row.getId(), 2,
                "废弃物处理", null, true, OPERATOR);
        assertTrue(!reapplied.getId().equals(first.getId()), "驳回后可重新申请（新单）");
        assertEquals(DefectiveDisposal.Status.PENDING_APPROVAL, reapplied.getStatus());
    }

    /** 执行时复核：申请后可用量被其他路径消耗，审批执行被库存层守卫拦截、弃置单保持待审批。 */
    @Test
    void disposal_approveRechecksAvailable() {
        WarehouseFixture fx = newWarehouseFixture("WD04");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-DSP-4");
        Inventory row = defectiveRow(fx, customer, product, 3);

        DefectiveDisposal disposal = disposalService.requestDisposal(TENANT, row.getId(), 3,
                "废弃物处理", null, true, OPERATOR);
        // 申请后经库存层直接处置 1 件（可用 3 → 2），使弃置量 3 超出执行时可用量
        inventoryService.disposeDefective(TENANT, row.getId(), 1, "DSP-OTHER", OPERATOR);

        BizException ex = assertThrows(BizException.class,
                () -> disposalService.approveDisposal(TENANT, disposal.getId(), "approver01"));
        assertTrue(ex.getMessage().contains("可用库存不足"));
        assertEquals(DefectiveDisposal.Status.PENDING_APPROVAL,
                disposalService.get(TENANT, disposal.getId()).getStatus(),
                "执行被拦时弃置单保持待审批、不推进");
    }
}
