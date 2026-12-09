package com.fleexspace.app;

import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.service.ExceptionParcelService;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 异常件队列行 wire 字段名对齐契约 WMS v1.0.17（ExceptionParcelQueueItem）：
 * 队列行处置去向字段名须为 dispositionCode（与契约 schema 及详情实体一致），
 * 不得再出现旧名 disposition。前端双读兼容的后端收口钉。
 */
@AutoConfigureMockMvc
class ExceptionParcelQueueWireTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "wire-test";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    ZoneRepository zoneRepository;
    @Autowired
    LocationRepository locationRepository;
    @Autowired
    ExceptionParcelService exceptionParcelService;

    private record Fx(long tenantId, long warehouseId, long locationId) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-QW-" + n, "队列字段租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("QWWH" + n);
        w.setName("QWWH" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("QWZ" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("QWL" + n);
        loc.setEnabled(true);
        locationRepository.save(loc);
        return new Fx(tid, w.getId(), loc.getId());
    }

    @Test
    void queueRow_usesDispositionCode_notLegacyDisposition() throws Exception {
        Fx fx = scenario();
        // 已关闭行：登记 → 以内置 EXC_RESTORED（RESTORE、无去向要求）确认处置关闭
        ExceptionParcel closed = exceptionParcelService.register(fx.tenantId(),
                new ExceptionParcelService.RegisterCommand(fx.warehouseId(), ExceptionParcel.Type.SHORTAGE,
                        "QW-TRK-CLOSED", null, null, 1, fx.locationId(), null, "少件"), OP);
        exceptionParcelService.confirmDisposition(fx.tenantId(), closed.getId(), "EXC_RESTORED",
                null, null, null, OP);
        // 未关闭行：仅登记，dispositionCode 应为 null、旧名同样不得出现
        exceptionParcelService.register(fx.tenantId(),
                new ExceptionParcelService.RegisterCommand(fx.warehouseId(), ExceptionParcel.Type.SHORTAGE,
                        "QW-TRK-OPEN", null, null, 1, fx.locationId(), null, "少件"), OP);

        mockMvc.perform(get("/api/wms/exception-parcels")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("status", "CLOSED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].dispositionCode").value("EXC_RESTORED"))
                .andExpect(jsonPath("$.data[0].disposition").doesNotExist());

        mockMvc.perform(get("/api/wms/exception-parcels")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId()))
                        .param("status", "OPEN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].dispositionCode").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data[0].disposition").doesNotExist());
    }
}
