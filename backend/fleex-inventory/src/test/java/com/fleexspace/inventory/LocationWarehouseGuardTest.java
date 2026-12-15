package com.fleexspace.inventory;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.StocktakeOrder;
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
 * 盘点 A5（backend §33 相邻观察收口）：库存内核「库位须属本仓」归属校验。
 * 异常件路径服务层已有 requireLocationInWarehouse；本包在内核一处收口其余入口——
 * putaway 入账、移库目标库位、按库位盘点范围（按箱上架在 fleex-inbound 同口径）。
 * 文案与异常件路径同式「库位不属于该仓库」（VALIDATION_FAILED）。
 * 系统虚拟库位是异常落点（规格 §1.2 第一原则）：归属校验不豁免——本仓虚拟库位照常放行，
 * 他仓虚拟库位同样拦截，异常落点口径不破。被拦时账本与流水分毫不动。
 */
class LocationWarehouseGuardTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;

    private record Fx(Warehouse wh, Location posLoc, Location virtualLoc,
                      Warehouse otherWh, Location otherPosLoc, Location otherVirtualLoc,
                      Customer customer, Product product) {
    }

    private Fx fixture(String code) {
        Warehouse wh = newWarehouse(code);
        Zone posZone = newZone(wh, code + "-ZP", Zone.ZoneType.POSITIVE);
        Location posLoc = newLocation(posZone, code + "-KW01");
        Location virtualLoc = newLocation(posZone, "Virtual_Location");
        virtualLoc.setSystemVirtual(true);
        locationRepository.save(virtualLoc);
        Warehouse otherWh = newWarehouse(code + "X");
        Zone otherZone = newZone(otherWh, code + "X-ZP", Zone.ZoneType.POSITIVE);
        Location otherPosLoc = newLocation(otherZone, code + "X-KW01");
        Location otherVirtualLoc = newLocation(otherZone, "Virtual_Location");
        otherVirtualLoc.setSystemVirtual(true);
        locationRepository.save(otherVirtualLoc);
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU-LOC-" + code);
        return new Fx(wh, posLoc, virtualLoc, otherWh, otherPosLoc, otherVirtualLoc, customer, product);
    }

    private InventoryService.PutawayCommand cmd(Fx fx, Long warehouseId, Location loc,
                                                  Inventory.Quality quality, int qty, String docNo) {
        return new InventoryService.PutawayCommand(fx.customer().getId(), warehouseId,
                fx.product().getId(), loc.getId(), LocalDate.of(2026, 12, 14), null, quality, qty,
                "LOC-GUARD", docNo);
    }

    private long rowCount(Fx fx, Long warehouseId) {
        return inventoryRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                TENANT, fx.customer().getId(), warehouseId, fx.product().getId()).size();
    }

    // ---------------------------------------------------------------- putaway 入账

    @Test
    void putaway_crossWarehouseLocation_blocked_nothingBooked() {
        Fx fx = fixture("WL01");
        BizException ex = assertThrows(BizException.class, () -> inventoryService.putaway(
                TENANT, cmd(fx, fx.wh().getId(), fx.otherPosLoc(), Inventory.Quality.POSITIVE, 3, "L-001"),
                OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("库位不属于该仓库"), "文案须明示归属: " + ex.getMessage());
        assertEquals(0, rowCount(fx, fx.wh().getId()), "被拦不得落账本行");
        assertEquals(0, txRepository.findByTenantIdAndDocNo(TENANT, "L-001").size(),
                "被拦不得落流水");
    }

    @Test
    void putaway_otherWarehouseVirtualLocation_blocked_ownVirtualExemptFromQualityOnly() {
        Fx fx = fixture("WL02");
        // 他仓虚拟库位：异常落点不跨仓，归属校验不豁免
        BizException ex = assertThrows(BizException.class, () -> inventoryService.putaway(
                TENANT, cmd(fx, fx.wh().getId(), fx.otherVirtualLoc(), Inventory.Quality.DEFECTIVE, 2, "L-002"),
                OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("库位不属于该仓库"), "文案须明示归属: " + ex.getMessage());
        assertEquals(0, rowCount(fx, fx.wh().getId()));
        // 本仓虚拟库位：质量豁免口径不变（次品可落异常落点）
        Inventory row = inventoryService.putaway(TENANT,
                cmd(fx, fx.wh().getId(), fx.virtualLoc(), Inventory.Quality.DEFECTIVE, 2, "L-002B"),
                OPERATOR);
        assertEquals(2, row.getQtyTotal());
    }

    @Test
    void putaway_ownWarehouseLocation_bookedNormally() {
        Fx fx = fixture("WL03");
        Inventory row = inventoryService.putaway(TENANT,
                cmd(fx, fx.wh().getId(), fx.posLoc(), Inventory.Quality.POSITIVE, 5, "L-003"), OPERATOR);
        assertEquals(5, row.getQtyTotal());
        assertEquals(fx.wh().getId(), row.getWarehouseId());
        assertEquals(fx.posLoc().getId(), row.getLocationId());
    }

    // ---------------------------------------------------------------- 移库目标

    @Test
    void createTransfer_crossWarehouseTarget_blocked_sourceUntouched() {
        Fx fx = fixture("WL04");
        Inventory source = inventoryService.putaway(TENANT,
                cmd(fx, fx.wh().getId(), fx.posLoc(), Inventory.Quality.POSITIVE, 10, "L-004A"), OPERATOR);
        BizException ex = assertThrows(BizException.class, () -> inventoryService.createTransfer(
                TENANT, source.getId(), fx.otherPosLoc().getId(), 4, "L-004T", OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("库位不属于该仓库"), "文案须明示归属: " + ex.getMessage());
        Inventory reread = inventoryService.getRow(TENANT, source.getId());
        assertEquals(10, reread.getQtyTotal(), "被拦源行总量不动");
        assertEquals(10, reread.getQtyAvailable(), "被拦源行可用量不动");
        assertEquals(0, txRepository.findByTenantIdAndDocNo(TENANT, "L-004T").size(),
                "被拦不得落移库流水");
    }

    // ---------------------------------------------------------------- 按库位盘点

    @Test
    void startStocktake_locationScopeCrossWarehouse_blocked() {
        Fx fx = fixture("WL05");
        inventoryService.putaway(TENANT,
                cmd(fx, fx.otherWh().getId(), fx.otherPosLoc(), Inventory.Quality.POSITIVE, 6, "L-005"),
                OPERATOR);
        // 盘点仓与库位所属仓不一致：范围行查无此仓行也须明示归属，不以「范围内无库存」掩盖
        BizException ex = assertThrows(BizException.class, () -> inventoryService.startStocktake(
                TENANT, fx.customer().getId(), fx.wh().getId(), StocktakeOrder.ScopeType.LOCATION,
                null, fx.otherPosLoc().getId(), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("库位不属于该仓库"), "文案须明示归属: " + ex.getMessage());
        // 本仓按库位盘点照常
        StocktakeOrder order = inventoryService.startStocktake(
                TENANT, fx.customer().getId(), fx.otherWh().getId(), StocktakeOrder.ScopeType.LOCATION,
                null, fx.otherPosLoc().getId(), OPERATOR);
        assertEquals(StocktakeOrder.Status.IN_PROGRESS, order.getStatus());
    }
}
