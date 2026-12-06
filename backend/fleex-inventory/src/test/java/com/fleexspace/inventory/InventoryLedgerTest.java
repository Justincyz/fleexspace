package com.fleexspace.inventory;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryLock;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.repo.InventoryLockRepository;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-03 账本基本口径：TC-WP03-001 / 002 / 003 / 005（用例库《领星证据全量测试用例库》）。
 */
class InventoryLedgerTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryQueryService queryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;
    @Autowired
    private InventoryLockRepository lockRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private record Fixture(Warehouse wh, Location loc, Customer customer, Product product) {
    }

    private Fixture fixture(String whCode) {
        Warehouse wh = newWarehouse(whCode);
        Zone zone = newZone(wh, whCode + "-AQ01", Zone.ZoneType.POSITIVE);
        Location loc = newLocation(zone, whCode + "-KW01");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-" + whCode);
        return new Fixture(wh, loc, customer, product);
    }

    private Inventory putaway(Fixture f, long warehouseId, int qty, LocalDate batch, String docNo) {
        return inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                f.customer().getId(), warehouseId, f.product().getId(), f.loc().getId(),
                batch, null, Inventory.Quality.POSITIVE, qty, "PUTAWAY", docNo), OPERATOR);
    }

    /** TC-WP03-001：恒等式 总=可用+锁定（不含在途）、按仓独立记账、汇总与行级自洽。 */
    @Test
    void tc001_identityPerWarehouseAndSummaryConsistent() {
        Fixture f = fixture("W001A");
        Warehouse wh2 = newWarehouse("W001B");
        Zone z2 = newZone(wh2, "W001B-AQ01", Zone.ZoneType.POSITIVE);
        Location loc2 = newLocation(z2, "W001B-KW01");

        Inventory row1 = putaway(f, f.wh().getId(), 10, LocalDate.of(2026, 11, 20), "PA-001-1");
        // 第二仓同客户同产品：库位属于第二仓，单独一行记账
        Inventory row2 = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                f.customer().getId(), wh2.getId(), f.product().getId(), loc2.getId(),
                LocalDate.of(2026, 11, 21), null, Inventory.Quality.POSITIVE, 4, "PUTAWAY", "PA-001-2"), OPERATOR);

        assertEquals(10, row1.getQtyTotal());
        assertEquals(10, row1.getQtyAvailable());
        assertEquals(0, row1.getQtyLocked());
        assertEquals(LocalDate.of(2026, 11, 20), row1.getBatchNo(), "批次号 = 上架日期");

        InventoryQueryService.StockSummary s1 = queryService.stockOf(
                TENANT, f.customer().getId(), f.wh().getId(), f.product().getId());
        assertEquals(10, s1.total());
        assertEquals(10, s1.available());
        assertEquals(0, s1.locked());
        assertEquals(0, s1.inTransit());
        InventoryQueryService.StockSummary s2 = queryService.stockOf(
                TENANT, f.customer().getId(), wh2.getId(), f.product().getId());
        assertEquals(4, s2.total(), "按仓独立记账，不跨仓汇总");

        // 锁定 3 后恒等式仍成立且汇总同步
        inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                "OBS-001", "OUTBOUND", f.customer().getId(), f.wh().getId(), f.product().getId(), 3), OPERATOR);
        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row1.getId()).orElseThrow();
        assertEquals(after.getQtyTotal(), after.getQtyAvailable() + after.getQtyLocked());
        assertEquals(10, after.getQtyTotal());
        assertEquals(7, after.getQtyAvailable());
        assertEquals(3, after.getQtyLocked());
        InventoryQueryService.StockSummary s1b = queryService.stockOf(
                TENANT, f.customer().getId(), f.wh().getId(), f.product().getId());
        assertEquals(10, s1b.total());
        assertEquals(7, s1b.available());
        assertEquals(3, s1b.locked());
        assertEquals(4, inventoryRepository.findByTenantIdAndId(TENANT, row2.getId()).orElseThrow().getQtyTotal());
    }

    /** TC-WP03-001（约束面）：DB CHECK 必须拒绝破坏恒等式的直接写库。 */
    @Test
    void tc001_checkConstraintRejectsBrokenIdentity() {
        Fixture f = fixture("W001C");
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "insert into inv_inventory (tenant_id, created_at, updated_at, customer_id, warehouse_id,"
                        + " product_id, location_id, batch_no, quality, qty_total, qty_available, qty_locked, qty_in_transit)"
                        + " values (1, now(), now(), ?, ?, ?, ?, DATE '2026-11-20', 'POSITIVE', 5, 3, 1, 0)",
                f.customer().getId(), f.wh().getId(), f.product().getId(), f.loc().getId()));
    }

    /** TC-WP03-002：锁定发生在提交同步时点且必须生成库存流水（领星原行为不记锁定流水，为缺陷，复刻修正）。 */
    @Test
    void tc002_lockGeneratesTransaction() {
        Fixture f = fixture("W002");
        Inventory row = putaway(f, f.wh().getId(), 14, LocalDate.of(2026, 11, 22), "PA-002");

        List<InventoryLock> locks = inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                "OBS-002", "OUTBOUND", f.customer().getId(), f.wh().getId(), f.product().getId(), 1), OPERATOR);
        assertEquals(1, locks.size());
        assertEquals(InventoryLock.Status.ACTIVE, locks.get(0).getStatus());

        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(14, after.getQtyTotal());
        assertEquals(13, after.getQtyAvailable());
        assertEquals(1, after.getQtyLocked());

        List<InventoryTransaction> txs = txRepository.findByTenantIdAndDocNo(TENANT, "OBS-002");
        assertEquals(1, txs.size(), "锁定必须落一条流水");
        InventoryTransaction lockTx = txs.get(0);
        assertEquals(InventoryTransaction.TxType.LOCK, lockTx.getType());
        assertEquals(0, lockTx.getDeltaTotal());
        assertEquals(-1, lockTx.getDeltaAvailable());
        assertEquals(1, lockTx.getDeltaLocked());
    }

    /** TC-WP03-003：扣减只发生在出库完成时点，锁定/拣货阶段总量不动。 */
    @Test
    void tc003_deductOnlyAtOutboundCompletion() {
        Fixture f = fixture("W003");
        Inventory row = putaway(f, f.wh().getId(), 5, LocalDate.of(2026, 11, 22), "PA-003");
        inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                "OBS-003", "OUTBOUND", f.customer().getId(), f.wh().getId(), f.product().getId(), 2), OPERATOR);

        Inventory locked = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(5, locked.getQtyTotal(), "锁定阶段不得扣减总量");
        assertEquals(3, locked.getQtyAvailable());
        assertEquals(2, locked.getQtyLocked());

        inventoryService.deductForOutbound(TENANT, "OBS-003", OPERATOR);
        Inventory done = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(3, done.getQtyTotal(), "出库完成时点才扣减");
        assertEquals(3, done.getQtyAvailable());
        assertEquals(0, done.getQtyLocked());

        List<InventoryTransaction> deductTxs = txRepository.findByTenantIdAndDocNo(TENANT, "OBS-003").stream()
                .filter(t -> t.getType() == InventoryTransaction.TxType.DEDUCT_OUT).toList();
        assertEquals(1, deductTxs.size());
        assertEquals(-2, deductTxs.get(0).getDeltaTotal());
        assertEquals(-2, deductTxs.get(0).getDeltaLocked());
        assertEquals(InventoryLock.Status.DEDUCTED,
                lockRepository.findByTenantIdAndDocNo(TENANT, "OBS-003").get(0).getStatus());
    }

    /** TC-WP03-005：截单取消后锁定完整释放、可用恢复（领星实测 14→13→14）。 */
    @Test
    void tc005_releaseRestoresAvailable() {
        Fixture f = fixture("W005");
        Inventory row = putaway(f, f.wh().getId(), 14, LocalDate.of(2026, 11, 22), "PA-005");
        inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                "OBS-005", "OUTBOUND", f.customer().getId(), f.wh().getId(), f.product().getId(), 1), OPERATOR);
        assertEquals(13, inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow().getQtyAvailable());

        inventoryService.releaseLock(TENANT, "OBS-005", OPERATOR);
        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(14, after.getQtyTotal());
        assertEquals(14, after.getQtyAvailable());
        assertEquals(0, after.getQtyLocked());
        assertEquals(InventoryLock.Status.RELEASED,
                lockRepository.findByTenantIdAndDocNo(TENANT, "OBS-005").get(0).getStatus());
        assertTrue(txRepository.findByTenantIdAndDocNo(TENANT, "OBS-005").stream()
                .anyMatch(t -> t.getType() == InventoryTransaction.TxType.RELEASE
                        && t.getDeltaAvailable() == 1 && t.getDeltaLocked() == -1));
    }
}
