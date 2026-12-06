package com.fleexspace.inventory;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryLock;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * WP-03 锁定分配策略：TC-WP03-004（★FIFO）、TC-WP03-012（次品不可出库）。
 * 排序口径（规格 §6.2）：失效日期 > 批次号 > SKU 可用数量 > 库位名称；
 * 实际锁定「有可用量的最早批次」——无可用量的批次必须跳过（批次 H §TC-H09 实测）。
 */
class FifoLockTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryRepository inventoryRepository;

    private record Fixture(Warehouse wh, Zone zone, Customer customer, Product product) {
    }

    private Fixture fixture(String whCode) {
        Warehouse wh = newWarehouse(whCode);
        Zone zone = newZone(wh, whCode + "-AQ01", Zone.ZoneType.POSITIVE);
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-" + whCode);
        return new Fixture(wh, zone, customer, product);
    }

    private Inventory putaway(Fixture f, String locCode, LocalDate batch, LocalDate expiry, int qty, String docNo) {
        Location loc = newLocation(f.zone(), locCode);
        return inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                f.customer().getId(), f.wh().getId(), f.product().getId(), loc.getId(),
                batch, expiry, Inventory.Quality.POSITIVE, qty, "PUTAWAY", docNo), OPERATOR);
    }

    private List<InventoryLock> lock(Fixture f, String docNo, int qty) {
        return inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                docNo, "OUTBOUND", f.customer().getId(), f.wh().getId(), f.product().getId(), qty), OPERATOR);
    }

    /** TC-WP03-004：批次 A 可用 0、批次 B 可用 2，下单 ×1 必须锁定 B（领星实测锁定 20261122 批次）。 */
    @Test
    void tc004_fifoSkipsBatchWithoutAvailable() {
        Fixture f = fixture("W004A");
        Inventory batchA = putaway(f, "KW-A", LocalDate.of(2026, 11, 20), null, 2, "PA-004-A");
        Inventory batchB = putaway(f, "KW-B", LocalDate.of(2026, 11, 22), null, 2, "PA-004-B");
        // 先把 A 的可用全部锁走（A: 总2/可用0/锁定2）
        lock(f, "OBS-004-FIRST", 2);
        Inventory aAfterFirst = inventoryRepository.findByTenantIdAndId(TENANT, batchA.getId()).orElseThrow();
        assertEquals(0, aAfterFirst.getQtyAvailable());
        assertEquals(2, aAfterFirst.getQtyLocked());

        List<InventoryLock> locks = lock(f, "OBS-004-SECOND", 1);
        assertEquals(1, locks.size());
        assertEquals(batchB.getId(), locks.get(0).getInventoryId(), "必须跳过无可用量的最早批次 A，锁定 B");
        Inventory bAfter = inventoryRepository.findByTenantIdAndId(TENANT, batchB.getId()).orElseThrow();
        assertEquals(1, bAfter.getQtyAvailable());
        assertEquals(1, bAfter.getQtyLocked());
    }

    /** TC-WP03-004（排序键一）：失效日期优先于批次号——批次晚但失效早者先锁。 */
    @Test
    void tc004_fifoExpiryDateBeatsBatchNo() {
        Fixture f = fixture("W004B");
        Inventory lateBatchEarlyExpiry = putaway(f, "KW-A", LocalDate.of(2026, 11, 25),
                LocalDate.of(2026, 12, 1), 2, "PA-004-X");
        Inventory earlyBatchLateExpiry = putaway(f, "KW-B", LocalDate.of(2026, 11, 20),
                LocalDate.of(2027, 6, 1), 2, "PA-004-Y");

        List<InventoryLock> locks = lock(f, "OBS-004-EXP", 1);
        assertEquals(lateBatchEarlyExpiry.getId(), locks.get(0).getInventoryId(),
                "失效日期是第一排序键，应先锁失效更早的行（尽管其批次更晚）");
        assertEquals(2, inventoryRepository.findByTenantIdAndId(TENANT, earlyBatchLateExpiry.getId())
                .orElseThrow().getQtyAvailable());
    }

    /** TC-WP03-004（排序键四）：批次、失效日期、可用量全同 → 库位名称序定胜负。 */
    @Test
    void tc004_fifoLocationCodeTiebreak() {
        Fixture f = fixture("W004C");
        Inventory kwB = putaway(f, "KW-B", LocalDate.of(2026, 11, 22), null, 1, "PA-004-LB");
        Inventory kwA = putaway(f, "KW-A", LocalDate.of(2026, 11, 22), null, 1, "PA-004-LA");

        List<InventoryLock> locks = lock(f, "OBS-004-LOC", 1);
        assertEquals(kwA.getId(), locks.get(0).getInventoryId(), "同等条件下库位名称小者先锁");
        assertEquals(1, inventoryRepository.findByTenantIdAndId(TENANT, kwB.getId()).orElseThrow().getQtyAvailable());
    }

    /** TC-WP03-012：次品库存不可被出库单锁定（选择器口径的服务端落点）。 */
    @Test
    void tc012_defectiveStockNotLockable() {
        Fixture f = fixture("W012");
        Zone defZone = newZone(f.wh(), "W012-AQ02", Zone.ZoneType.DEFECTIVE);
        Location defLoc = newLocation(defZone, "KW-D1");
        Inventory defective = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                f.customer().getId(), f.wh().getId(), f.product().getId(), defLoc.getId(),
                LocalDate.of(2026, 11, 22), null, Inventory.Quality.DEFECTIVE, 5, "RT-012", "RETURN"), OPERATOR);

        BizException ex = assertThrows(BizException.class, () -> lock(f, "OBS-012", 1));
        assertEquals(ErrorCode.INSUFFICIENT_STOCK, ex.errorCode());
        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, defective.getId()).orElseThrow();
        assertEquals(5, after.getQtyAvailable(), "次品行不得被动用");
        assertEquals(0, after.getQtyLocked());
    }
}
