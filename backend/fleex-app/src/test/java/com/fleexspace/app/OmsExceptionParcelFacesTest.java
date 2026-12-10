package com.fleexspace.app;

import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.service.ExceptionParcelService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMS 异常件只读可见面·REST 级（契约 OMS v1.0.16）：
 * 规格 §10.1「异常件（破损/缺货）」行队列 = WMS 异常件队列 + OMS 可见——本面包补
 * 现场登记异常件（ExceptionParcel）的 OMS 只读腿（认领/差异在 OMS 已有各自双端面）。
 * ① GET /api/oms/exception-parcels 客户维度列表——范围由账号归属客户决定
 * （OmsAccountService.getAccount，不接受自报 customerId 扩权，OMS 入库列表面包
 * 同口径），行形状与 WMS 队列行（ExceptionParcelService.QueueItem）逐项对齐、
 * 落点（locationId/locationCode）不得为空；status/type/仓库/创建时间窗筛选 + 分页；
 * ② GET /api/oms/exception-parcels/{id} 详情——单据 + 落点编码 + 处置留痕（actions），
 * 他客户/无主件/不存在一律 404 不泄露存在性；
 * ③ 只读面无写端点（POST/PUT/DELETE 回 405）。
 * 造景走服务层，断言只走 REST。
 */
@AutoConfigureMockMvc
class OmsExceptionParcelFacesTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "oep-op";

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
    CustomerService customerService;
    @Autowired
    ExceptionParcelService exceptionParcelService;

    private record Fx(long tenantId, Warehouse w1, Warehouse w2, long loc1, long locVirtual, long loc2,
                      Customer custA, Customer custB, String accountA, String accountB) {
    }

    private Warehouse newWarehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private Location newLocation(long tid, long warehouseId, String zoneCode, String locCode,
                                 boolean systemVirtual) {
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(warehouseId);
        zone.setCode(zoneCode);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode(locCode);
        loc.setEnabled(true);
        loc.setSystemVirtual(systemVirtual);
        return locationRepository.save(loc);
    }

    private Customer newCustomer(long tid, int n, String tag, Set<Long> usableWarehouseIds) {
        String account = "oep" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "异常件面客户" + tag + n, tag + " Co.", "US", account, "Oep!23456789",
                account + "@example.com", "18900000041", true,
                usableWarehouseIds, account + "@example.com", "18900000041"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-OEP-" + n, "异常件面租户" + n, "5PAE").getId();
        Warehouse w1 = newWarehouse(tid, "OEPWH1-" + n);
        Warehouse w2 = newWarehouse(tid, "OEPWH2-" + n);
        Location loc1 = newLocation(tid, w1.getId(), "OEPZ1-" + n, "OEPKW01-" + n, false);
        Location locVirtual = newLocation(tid, w1.getId(), "OEPZV-" + n, "OEP-ABN-" + n, true);
        Location loc2 = newLocation(tid, w2.getId(), "OEPZ2-" + n, "OEPKW02-" + n, false);
        Customer custA = newCustomer(tid, n, "A", Set.of(w1.getId(), w2.getId()));
        Customer custB = newCustomer(tid, n, "B", Set.of(w1.getId()));
        return new Fx(tid, w1, w2, loc1.getId(), locVirtual.getId(), loc2.getId(),
                custA, custB, "oepA" + n, "oepB" + n);
    }

    private ExceptionParcel register(Fx fx, Long customerId, Warehouse warehouse, long locationId,
                                     ExceptionParcel.Type type, String trackingNo, int qty) {
        return exceptionParcelService.register(fx.tenantId(), new ExceptionParcelService.RegisterCommand(
                warehouse.getId(), type, trackingNo, customerId, null, qty, locationId, null, "现场登记"), OP);
    }

    /** A 三件（待处理破损 / 已移异常区少货 / 已处置关闭）+ B 一件 + 无主一件。 */
    private record Parcels(ExceptionParcel a1, ExceptionParcel a2, ExceptionParcel a3,
                           ExceptionParcel b1, ExceptionParcel ownerless) {
    }

    private Parcels seedParcels(Fx fx) {
        ExceptionParcel a1 = register(fx, fx.custA().getId(), fx.w1(), fx.loc1(),
                ExceptionParcel.Type.DAMAGED, "OEP-TRK-A1", 2);
        ExceptionParcel a2 = register(fx, fx.custA().getId(), fx.w1(), fx.loc1(),
                ExceptionParcel.Type.SHORTAGE, "OEP-TRK-A2", 1);
        exceptionParcelService.moveToAbnormalZone(fx.tenantId(), a2.getId(), "移入异常区", OP);
        ExceptionParcel a3 = register(fx, fx.custA().getId(), fx.w2(), fx.loc2(),
                ExceptionParcel.Type.DAMAGED, "OEP-TRK-A3", 1);
        exceptionParcelService.confirmDisposition(fx.tenantId(), a3.getId(), "EXC_RESTORED",
                null, null, null, OP);
        ExceptionParcel b1 = register(fx, fx.custB().getId(), fx.w1(), fx.loc1(),
                ExceptionParcel.Type.DAMAGED, "OEP-TRK-B1", 1);
        ExceptionParcel ownerless = register(fx, null, fx.w1(), fx.loc1(),
                ExceptionParcel.Type.DAMAGED, "OEP-TRK-N1", 1);
        return new Parcels(a1, a2, a3, b1, ownerless);
    }

    // ---------------------------------------------------------- ① 客户维度列表

    @Test
    void omsExceptionParcelList_customerScopeFiltersPaginationAndWindow() throws Exception {
        Fx fx = scenario();
        Parcels p = seedParcels(fx);

        // 客户范围：A 只见自己的 3 件（id 降序），他客户与无主件不出现；行形状与 WMS 队列行对齐、落点非空
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(3)))
                .andExpect(jsonPath("$.data.items[0].sourceId").value(p.a3().getId()))
                .andExpect(jsonPath("$.data.items[1].sourceId").value(p.a2().getId()))
                .andExpect(jsonPath("$.data.items[2].sourceId").value(p.a1().getId()))
                .andExpect(jsonPath("$.data.items[0].source").value("SITE_PARCEL"))
                .andExpect(jsonPath("$.data.items[0].queue").value("WMS_EXCEPTION"))
                .andExpect(jsonPath("$.data.items[0].customerId").value(fx.custA().getId()))
                .andExpect(jsonPath("$.data.items[0].docNo").value(p.a3().getDocNo()))
                .andExpect(jsonPath("$.data.items[0].status").value("CLOSED"))
                .andExpect(jsonPath("$.data.items[0].dispositionCode").value("EXC_RESTORED"))
                .andExpect(jsonPath("$.data.items[0].locationId").value(fx.loc2()))
                .andExpect(jsonPath("$.data.items[0].locationCode").value(notNullValue()))
                .andExpect(jsonPath("$.data.items[0].registeredAt").value(notNullValue()))
                // a2 已移入异常区：落点为系统虚拟库位
                .andExpect(jsonPath("$.data.items[1].locationId").value(fx.locVirtual()))
                .andExpect(jsonPath("$.data.items[1].status").value("PENDING"))
                .andExpect(jsonPath("$.data.items[2].locationId").value(fx.loc1()))
                .andExpect(jsonPath("$.data.items[2].type").value("DAMAGED"))
                .andExpect(jsonPath("$.data.items[2].qty").value(2))
                .andExpect(jsonPath("$.data.items[2].trackingNo").value("OEP-TRK-A1"));
        // B 只见自己的 1 件
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountB()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].sourceId").value(p.b1().getId()));

        // status 筛选（来源实体状态原文）
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("status", "CLOSED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].sourceId").value(p.a3().getId()));
        // type 筛选（归一类型与 WMS 队列同值）
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("type", "SHORTAGE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].sourceId").value(p.a2().getId()));
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("type", "DAMAGED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        // 仓库筛选
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA())
                        .param("warehouseId", String.valueOf(fx.w2().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].sourceId").value(p.a3().getId()));

        // 创建时间窗：[from, to] 双闭命中 3；未来窗 0；from 晚于 to 回 400 明示
        String from = Instant.now().minus(1, ChronoUnit.HOURS).toString();
        String to = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("createdFrom", from).param("createdTo", to))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));
        String futureFrom = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        String futureTo = Instant.now().plus(2, ChronoUnit.HOURS).toString();
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA())
                        .param("createdFrom", futureFrom).param("createdTo", futureTo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("createdFrom", to).param("createdTo", from))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 分页：size=2 两页合集 = 全集、total 恒 3；分页非法回 400
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].sourceId").value(p.a3().getId()));
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].sourceId").value(p.a1().getId()));
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()).param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 账号不存在 → 404 ACCOUNT_NOT_FOUND
        mockMvc.perform(get("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", "oepNoSuchAccount"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    // ---------------------------------------------------------- ② 客户维度详情

    @Test
    void omsExceptionParcelDetail_ownParcelWithActions_othersNotFound() throws Exception {
        Fx fx = scenario();
        Parcels p = seedParcels(fx);

        // 本客户详情：单据 + 落点编码 + 处置留痕（登记 → 移入异常区，id 升序）
        mockMvc.perform(get("/api/oms/exception-parcels/" + p.a2().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parcel.id").value(p.a2().getId()))
                .andExpect(jsonPath("$.data.parcel.docNo").value(p.a2().getDocNo()))
                .andExpect(jsonPath("$.data.parcel.customerId").value(fx.custA().getId()))
                .andExpect(jsonPath("$.data.parcel.locationId").value(fx.locVirtual()))
                .andExpect(jsonPath("$.data.locationCode").value(notNullValue()))
                .andExpect(jsonPath("$.data.actions", hasSize(2)))
                .andExpect(jsonPath("$.data.actions[0].action").value("REGISTER"))
                .andExpect(jsonPath("$.data.actions[1].action").value("MOVE_TO_ABNORMAL_ZONE"))
                .andExpect(jsonPath("$.data.actions[1].detail").value(notNullValue()));
        // 已关闭件详情：处置去向与关闭时间留痕可见
        mockMvc.perform(get("/api/oms/exception-parcels/" + p.a3().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parcel.status").value("CLOSED"))
                .andExpect(jsonPath("$.data.parcel.dispositionCode").value("EXC_RESTORED"))
                .andExpect(jsonPath("$.data.parcel.closedAt").value(notNullValue()))
                .andExpect(jsonPath("$.data.actions", hasSize(2)))
                .andExpect(jsonPath("$.data.actions[1].action").value("CONFIRM_DISPOSITION"));

        // 他客户件 → 404 不泄露存在性
        mockMvc.perform(get("/api/oms/exception-parcels/" + p.b1().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 无主件 → 404（无客户归属，不对任何客户可见）
        mockMvc.perform(get("/api/oms/exception-parcels/" + p.ownerless().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 不存在 → 404
        mockMvc.perform(get("/api/oms/exception-parcels/999999999")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // 账号不存在 → 404 ACCOUNT_NOT_FOUND
        mockMvc.perform(get("/api/oms/exception-parcels/" + p.a1().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", "oepNoSuchAccount"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    // ---------------------------------------------------------- ③ 只读面无写端点

    @Test
    void omsExceptionParcelFaces_readOnly_noWriteEndpoints() throws Exception {
        Fx fx = scenario();
        Parcels p = seedParcels(fx);

        mockMvc.perform(post("/api/oms/exception-parcels").header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.accountA()))
                .andExpect(status().isMethodNotAllowed());
        mockMvc.perform(post("/api/oms/exception-parcels/" + p.a1().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isMethodNotAllowed());
        mockMvc.perform(put("/api/oms/exception-parcels/" + p.a1().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isMethodNotAllowed());
        mockMvc.perform(delete("/api/oms/exception-parcels/" + p.a1().getId())
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.accountA()))
                .andExpect(status().isMethodNotAllowed());
    }
}
