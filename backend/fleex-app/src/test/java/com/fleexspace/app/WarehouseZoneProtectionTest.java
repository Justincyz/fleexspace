package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TC-WP02-001：仓库编码租户内唯一——与停用仓撞码同样拒绝；停用仓退出业务下拉口径但全量列表仍在（历史不断链）。
 * TC-WP02-009：库区/库位类型口径（库位质量 = 其库区类型）+ 系统虚拟库区/库位受保护不可删、
 * 且不出现在业务库位口径中（异常落点体系的基础对象，规格 §4.3/§5.2）。
 */
class WarehouseZoneProtectionTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseService warehouseService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private Long newTenantId() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-WZ-" + n, "仓库租户" + n, "5PAE").getId();
    }

    @Test
    void warehouseCode_uniqueEvenAgainstDisabledWarehouse() {
        Long tid = newTenantId();
        String code = "WZWH-" + SEQ.incrementAndGet();
        Warehouse w = warehouseService.createWarehouse(tid, code, "主仓", "USD", "UTC", null, "op");
        assertThatThrownBy(() -> warehouseService.createWarehouse(tid, code, "撞码仓", "USD", "UTC", null, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);

        // 停用后：业务口径（下单选仓等）排除，全量列表保留；撞码仍拒绝
        warehouseService.updateWarehouse(tid, w.getId(), null, null, null, null, null, false, "op");
        assertThat(warehouseService.listBusinessWarehouses(tid)).extracting(Warehouse::getId)
                .doesNotContain(w.getId());
        assertThat(warehouseService.listWarehouses(tid)).extracting(Warehouse::getId)
                .contains(w.getId());
        assertThatThrownBy(() -> warehouseService.createWarehouse(tid, code, "停用撞码仓", "USD", "UTC", null, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
    }

    @Test
    void createZoneOmittingTypeRejectedWithClearMessage() {
        // D-20-01 同类排查：库区类型落 md_zone.type NOT NULL 列且决定库存质量归属，
        // 省略须明示拦截（400），不许直传 null 落库回 500、更不许静默默认成正品区。
        Long tid = newTenantId();
        Warehouse w = warehouseService.createWarehouse(tid, "WZWH3-" + SEQ.incrementAndGet(),
                "类型仓", "USD", "UTC", null, "op");
        assertThatThrownBy(() -> warehouseService.createZone(tid, w.getId(), "Z-NOTYPE", null, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void virtualZoneAndLocation_areProtectedAndHiddenFromBusinessLists() {
        Long tid = newTenantId();
        Warehouse w = warehouseService.createWarehouse(tid, "WZWH2-" + SEQ.incrementAndGet(),
                "保护仓", "USD", "UTC", null, "op");
        Zone pos = warehouseService.createZone(tid, w.getId(), "ZP", Zone.ZoneType.POSITIVE, "op");
        Zone def = warehouseService.createZone(tid, w.getId(), "ZD", Zone.ZoneType.DEFECTIVE, "op");
        Zone virtual = warehouseService.createZone(tid, w.getId(), "Virtual_Zone",
                Zone.ZoneType.POSITIVE, true, "op");
        Location normalLoc = warehouseService.createLocation(tid, pos.getId(), "KW-01", false, "op");
        Location defLoc = warehouseService.createLocation(tid, def.getId(), "KW-02", false, "op");
        Location virtualLoc = warehouseService.createLocation(tid, pos.getId(), "Virtual_Location", true, "op");

        // 虚拟对象删除受保护
        assertThatThrownBy(() -> warehouseService.deleteZone(tid, virtual.getId(), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.SYSTEM_OBJECT_PROTECTED);
        assertThatThrownBy(() -> warehouseService.deleteLocation(tid, virtualLoc.getId(), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.SYSTEM_OBJECT_PROTECTED);

        // 业务库位口径排除虚拟库位，全量口径保留
        assertThat(warehouseService.listLocationsForBusiness(tid, pos.getId()))
                .extracting(Location::getId)
                .containsExactly(normalLoc.getId());
        assertThat(warehouseService.listLocations(tid, pos.getId()))
                .extracting(Location::getId)
                .containsExactlyInAnyOrder(normalLoc.getId(), virtualLoc.getId());

        // 库位质量口径 = 所在库区类型
        assertThat(warehouseService.zoneTypeOfLocation(tid, normalLoc.getId())).isEqualTo(Zone.ZoneType.POSITIVE);
        assertThat(warehouseService.zoneTypeOfLocation(tid, defLoc.getId())).isEqualTo(Zone.ZoneType.DEFECTIVE);

        // 普通库位可正常删除
        warehouseService.deleteLocation(tid, defLoc.getId(), "op");
        assertThat(warehouseService.listLocations(tid, def.getId())).isEmpty();
    }
}
