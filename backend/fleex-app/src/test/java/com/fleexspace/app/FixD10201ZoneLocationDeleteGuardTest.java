package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * D-102-01（QA 第 102 轮实锤）：DELETE /api/omp/zones/{id} 删下有库位的库区曾回 200
 * 直接删除、库位孤儿化（md_location 无 FK、UI 按区回读不再呈现，无落点无队列），
 * 与 UI 删除确认文案「库区下库位须先清空」口径相悖。
 * 修复：删区前校验下有库位即拦截（VALIDATION_FAILED，与箱型/产品被引用删除同口径）；
 * 同类删除面排查——删库位同理：已有库存账本行引用的库位删除会孤儿化账本，一并拦截。
 */
class FixD10201ZoneLocationDeleteGuardTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseService warehouseService;
    @Autowired
    InventoryRepository inventoryRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private Long newTenantId() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-D102-" + n, "删区守卫租户" + n, "5PAE").getId();
    }

    @Test
    void deleteZoneWithLocations_rejected_zoneAndLocationsRemain() {
        Long tid = newTenantId();
        Warehouse w = warehouseService.createWarehouse(tid, "D102WH-" + SEQ.incrementAndGet(),
                "守卫仓", "USD", "UTC", null, "op");
        Zone zone = warehouseService.createZone(tid, w.getId(), "ZP", Zone.ZoneType.POSITIVE, "op");
        Location loc = warehouseService.createLocation(tid, zone.getId(), "KW-01", false, "op");

        assertThatThrownBy(() -> warehouseService.deleteZone(tid, zone.getId(), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);

        // 库区与库位均仍在（不孤儿化）
        assertThat(warehouseService.listZones(tid, w.getId())).extracting(Zone::getId)
                .contains(zone.getId());
        assertThat(warehouseService.listLocations(tid, zone.getId())).extracting(Location::getId)
                .containsExactly(loc.getId());

        // 清空库位后删区放行（UI 口径「须先清空」）
        warehouseService.deleteLocation(tid, loc.getId(), "op");
        warehouseService.deleteZone(tid, zone.getId(), "op");
        assertThat(warehouseService.listZones(tid, w.getId())).isEmpty();
    }

    @Test
    void deleteLocationWithInventoryLedger_rejected_locationRemains() {
        Long tid = newTenantId();
        Warehouse w = warehouseService.createWarehouse(tid, "D102WH2-" + SEQ.incrementAndGet(),
                "守卫仓2", "USD", "UTC", null, "op");
        Zone zone = warehouseService.createZone(tid, w.getId(), "ZP", Zone.ZoneType.POSITIVE, "op");
        Location loc = warehouseService.createLocation(tid, zone.getId(), "KW-01", false, "op");
        Location empty = warehouseService.createLocation(tid, zone.getId(), "KW-02", false, "op");

        Inventory inv = new Inventory();
        inv.setTenantId(tid);
        inv.setCustomerId(1L);
        inv.setWarehouseId(w.getId());
        inv.setProductId(1L);
        inv.setLocationId(loc.getId());
        inv.setBatchNo(LocalDate.now());
        inv.setQtyTotal(5);
        inv.setQtyAvailable(5);
        inventoryRepository.save(inv);

        assertThatThrownBy(() -> warehouseService.deleteLocation(tid, loc.getId(), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThat(warehouseService.listLocations(tid, zone.getId())).extracting(Location::getId)
                .contains(loc.getId());

        // 无账本引用的库位删除放行
        warehouseService.deleteLocation(tid, empty.getId(), "op");
        assertThat(warehouseService.listLocations(tid, zone.getId())).extracting(Location::getId)
                .doesNotContain(empty.getId());
    }
}
