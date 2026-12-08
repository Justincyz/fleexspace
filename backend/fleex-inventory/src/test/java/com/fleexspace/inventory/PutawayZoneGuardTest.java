package com.fleexspace.inventory;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.inventory.service.InventoryQueryService;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D-23-01 修复（QA 第 23 轮登记 S3）：库存内核 putaway 质量↔库区守卫 + O-23-01 分质量汇总。
 * 口径：POSITIVE 质量只能入 POSITIVE 库区、DEFECTIVE 只能入 DEFECTIVE 库区（TC-WP02-009）；
 * 系统虚拟库位/库区是异常与暂存的既定落点（规格 §1.2 第一原则），豁免匹配、质量不限。
 * 守卫在内核一处收口：一切经 putaway 入账的路径（入库上架/退件处置/异常件转次品/
 * 拆箱转产品/销毁入账）同受约束，被拦时账本与流水分毫不动。
 */
class PutawayZoneGuardTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryQueryService queryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;

    private record Fx(Warehouse wh, Location posLoc, Location defLoc, Location virtualLoc,
                      Customer customer, Product product) {
    }

    private Fx fixture(String code) {
        Warehouse wh = newWarehouse(code);
        Zone posZone = newZone(wh, code + "-ZP", Zone.ZoneType.POSITIVE);
        Location posLoc = newLocation(posZone, code + "-KW01");
        Zone defZone = newZone(wh, code + "-ZC", Zone.ZoneType.DEFECTIVE);
        Location defLoc = newLocation(defZone, code + "-KW02");
        Location virtualLoc = newLocation(posZone, "Virtual_Location");
        virtualLoc.setSystemVirtual(true);
        locationRepository.save(virtualLoc);
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-GRD-" + code);
        return new Fx(wh, posLoc, defLoc, virtualLoc, customer, product);
    }

    private InventoryService.PutawayCommand cmd(Fx fx, Location loc, Inventory.Quality quality, int qty,
                                                  String docNo) {
        return new InventoryService.PutawayCommand(fx.customer().getId(), fx.wh().getId(),
                fx.product().getId(), loc.getId(), LocalDate.of(2026, 12, 8), null, quality, qty,
                "GUARD", docNo);
    }

    private long rowCount(Fx fx) {
        return inventoryRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                TENANT, fx.customer().getId(), fx.wh().getId(), fx.product().getId()).size();
    }

    // ---------------------------------------------------------------- 守卫拦截

    @Test
    void positiveIntoDefectiveZone_blocked_nothingBooked() {
        Fx fx = fixture("WG01");
        BizException ex = assertThrows(BizException.class, () -> inventoryService.putaway(
                TENANT, cmd(fx, fx.defLoc(), Inventory.Quality.POSITIVE, 3, "G-001"), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("正品") && ex.getMessage().contains("次品区"),
                "文案须明示质量与库区: " + ex.getMessage());
        assertEquals(0, rowCount(fx), "被拦不得落账本行");
        assertEquals(0, txRepository.findByTenantIdAndDocNo(TENANT, "G-001").size(),
                "被拦不得落流水");
    }

    @Test
    void defectiveIntoPositiveZone_blocked_nothingBooked() {
        Fx fx = fixture("WG02");
        BizException ex = assertThrows(BizException.class, () -> inventoryService.putaway(
                TENANT, cmd(fx, fx.posLoc(), Inventory.Quality.DEFECTIVE, 2, "G-002"), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("次品") && ex.getMessage().contains("正品区"),
                "文案须明示质量与库区: " + ex.getMessage());
        assertEquals(0, rowCount(fx), "被拦不得落账本行");
    }

    @Test
    void unknownLocation_notFound() {
        Fx fx = fixture("WG03");
        BizException ex = assertThrows(BizException.class, () -> inventoryService.putaway(
                TENANT, new InventoryService.PutawayCommand(fx.customer().getId(), fx.wh().getId(),
                        fx.product().getId(), 999_999L, LocalDate.of(2026, 12, 8), null,
                        Inventory.Quality.POSITIVE, 1, "GUARD", "G-003"), OPERATOR));
        assertEquals(ErrorCode.NOT_FOUND, ex.errorCode());
        assertEquals(0, rowCount(fx));
    }

    // ---------------------------------------------------------------- 匹配与豁免放行

    @Test
    void matchingPairs_bookedNormally() {
        Fx fx = fixture("WG04");
        Inventory pos = inventoryService.putaway(TENANT,
                cmd(fx, fx.posLoc(), Inventory.Quality.POSITIVE, 5, "G-004A"), OPERATOR);
        assertEquals(5, pos.getQtyTotal());
        Inventory def = inventoryService.putaway(TENANT,
                cmd(fx, fx.defLoc(), Inventory.Quality.DEFECTIVE, 3, "G-004B"), OPERATOR);
        assertEquals(3, def.getQtyTotal());
        assertEquals(2, rowCount(fx));
    }

    @Test
    void defectiveIntoVirtualLocation_exempt() {
        Fx fx = fixture("WG05");
        // 虚拟库位位于正品区（种子/夹具同构）：异常落点豁免匹配，次品可落
        Inventory row = inventoryService.putaway(TENANT,
                cmd(fx, fx.virtualLoc(), Inventory.Quality.DEFECTIVE, 2, "G-005"), OPERATOR);
        assertEquals(2, row.getQtyTotal());
        assertEquals(Inventory.Quality.DEFECTIVE, row.getQuality());
    }

    @Test
    void defectiveIntoVirtualZone_exempt() {
        Fx fx = fixture("WG06");
        Zone vz = newZone(fx.wh(), "WG06-ZV", Zone.ZoneType.POSITIVE);
        vz.setSystemVirtual(true);
        zoneRepository.save(vz);
        Location vLoc = newLocation(vz, "WG06-VL01");
        Inventory row = inventoryService.putaway(TENANT,
                cmd(fx, vLoc, Inventory.Quality.DEFECTIVE, 1, "G-006"), OPERATOR);
        assertEquals(1, row.getQtyTotal());
    }

    // ---------------------------------------------------------------- O-23-01 分质量汇总

    @Test
    void stockOf_splitByQuality_matchesLedgerAndAggregates() {
        Fx fx = fixture("WG07");
        Inventory posRow = inventoryService.putaway(TENANT,
                cmd(fx, fx.posLoc(), Inventory.Quality.POSITIVE, 10, "G-007A"), OPERATOR);
        Inventory defRow = inventoryService.putaway(TENANT,
                cmd(fx, fx.defLoc(), Inventory.Quality.DEFECTIVE, 4, "G-007B"), OPERATOR);
        inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                "G-007-LOCK", "OUTBOUND", fx.customer().getId(), fx.wh().getId(),
                fx.product().getId(), 3), OPERATOR);

        InventoryQueryService.StockSummary s = queryService.stockOf(
                TENANT, fx.customer().getId(), fx.wh().getId(), fx.product().getId());
        // 全质量汇总（既有口径不变）
        assertEquals(14, s.total());
        assertEquals(11, s.available());
        assertEquals(3, s.locked());
        // 分质量呈现（O-23-01 裁定）：正品可用与出库正品口径一致，次品单列
        assertEquals(10, s.positiveTotal());
        assertEquals(7, s.positiveAvailable());
        assertEquals(3, s.positiveLocked());
        assertEquals(4, s.defectiveTotal());
        assertEquals(4, s.defectiveAvailable());
        assertEquals(0, s.defectiveLocked());
        // 与账本对账：分项之和 = 汇总；逐行账面 = 流水重演
        assertEquals(s.total(), s.positiveTotal() + s.defectiveTotal());
        assertEquals(s.available(), s.positiveAvailable() + s.defectiveAvailable());
        assertEquals(posRow.getQtyTotal(), queryService.replayTotal(TENANT, posRow.getId()));
        assertEquals(defRow.getQtyTotal(), queryService.replayTotal(TENANT, defRow.getId()));
    }
}
