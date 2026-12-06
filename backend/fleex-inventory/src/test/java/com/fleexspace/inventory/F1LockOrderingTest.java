package com.fleexspace.inventory;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.repo.InventoryLockRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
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
 * 复核 F1（规格 §5.2 / §6.2 / §10.1）：先校验、后锁定——
 * 校验失败的订单永不锁定；已锁定的在异常单生成时自动释放并留痕。
 * 领星实测为竞态（批次 H 一锁一未锁、批次 L1 均未锁），复刻取「不锁定」为唯一行为。
 */
class F1LockOrderingTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;
    @Autowired
    private InventoryLockRepository lockRepository;

    /** F1-前半：校验失败 → 异常直接上抛，库存分毫未动、无锁定流水、无锁定明细。 */
    @Test
    void f1_validationFailureNeverLocks() {
        Warehouse wh = newWarehouse("WF1A");
        Zone zone = newZone(wh, "WF1A-AQ01", Zone.ZoneType.POSITIVE);
        Location loc = newLocation(zone, "WF1A-KW01");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-WF1A");
        Inventory row = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), wh.getId(), product.getId(), loc.getId(),
                LocalDate.of(2026, 11, 22), null, Inventory.Quality.POSITIVE, 3, "PUTAWAY", "PA-F1A"), OPERATOR);

        InventoryService.LockCommand cmd = new InventoryService.LockCommand(
                "OBS-F1A", "OUTBOUND", customer.getId(), wh.getId(), product.getId(), 2);
        BizException ex = assertThrows(BizException.class, () -> inventoryService.lockWithPreCheck(
                TENANT, cmd, () -> {
                    throw new BizException(ErrorCode.VALIDATION_FAILED, "分区称重校验失败：收件邮编超出分区范围");
                }, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());

        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(3, after.getQtyAvailable());
        assertEquals(0, after.getQtyLocked());
        assertTrue(txRepository.findByTenantIdAndDocNo(TENANT, "OBS-F1A").isEmpty(), "校验失败不得产生锁定流水");
        assertTrue(lockRepository.findByTenantIdAndDocNo(TENANT, "OBS-F1A").isEmpty(), "校验失败不得产生锁定明细");
    }

    /** F1-后半：同步时已锁定、随后校验失败落异常 → 自动释放锁定并在流水留痕（§10.1 分区称重校验失败行）。 */
    @Test
    void f1_abnormalReleasesLockWithTrace() {
        Warehouse wh = newWarehouse("WF1B");
        Zone zone = newZone(wh, "WF1B-AQ01", Zone.ZoneType.POSITIVE);
        Location loc = newLocation(zone, "WF1B-KW01");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-WF1B");
        Inventory row = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), wh.getId(), product.getId(), loc.getId(),
                LocalDate.of(2026, 11, 22), null, Inventory.Quality.POSITIVE, 3, "PUTAWAY", "PA-F1B"), OPERATOR);

        inventoryService.lockForOrder(TENANT, new InventoryService.LockCommand(
                "OBS-F1B", "OUTBOUND", customer.getId(), wh.getId(), product.getId(), 3), OPERATOR);
        assertEquals(0, inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow().getQtyAvailable());

        inventoryService.releaseForAbnormal(TENANT, "OBS-F1B", "分区称重校验：计费重超出渠道重量段", OPERATOR);
        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(3, after.getQtyTotal());
        assertEquals(3, after.getQtyAvailable(), "异常落单必须自动释放锁定");
        assertEquals(0, after.getQtyLocked());

        InventoryTransaction releaseTx = txRepository.findByTenantIdAndDocNo(TENANT, "OBS-F1B").stream()
                .filter(t -> t.getType() == InventoryTransaction.TxType.RELEASE).findFirst().orElseThrow();
        assertTrue(releaseTx.getRemark() != null && releaseTx.getRemark().contains("分区称重校验"),
                "释放流水必须留痕异常原因");
    }
}
