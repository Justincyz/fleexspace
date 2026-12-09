package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 次品弃置 REST 端点（契约 WMS v1.0.15，D0010；TC-WP03-011 末腿 DEFECTIVE_DISPOSE 的 REST 可达证明）：
 * ① 申请须二次确认（未确认 400 原文）；② 审批执行 → 次品库存减少 + DEFECTIVE_DISPOSE 流水
 * 经 transactions 端点回查（单据号 = 弃置单号）+ 弃置费用单号回填；③ 正品行申请 400；
 * ④ 驳回后库存不动。造景走服务层（与 InventoryAdjustEndpointsTest 同口径），断言只走 REST。
 */
@AutoConfigureMockMvc
class DefectiveDisposalEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "dsp-op";
    private static final ZoneId TZ = ZoneId.of("America/Los_Angeles");

    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper objectMapper;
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
    ProductRepository productRepository;
    @Autowired
    InventoryService inventoryService;

    private record Fx(long tenantId, Warehouse wh, long positiveLocationId, long defectiveLocationId,
                      Customer customer, Product product) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-DSP-" + n, "弃置租户" + n, "5PAE").getId();

        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("DSPWH-" + n);
        w.setName("DSPWH-" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);

        Zone pz = zone(tid, w, "DSPZP-" + n, Zone.ZoneType.POSITIVE);
        Zone dz = zone(tid, w, "DSPZC-" + n, Zone.ZoneType.DEFECTIVE);
        Location pl = location(tid, pz, "DSPKW01");
        Location dl = location(tid, dz, "DSPKW02");

        String account = "dspcust" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "弃置客户" + n, "DSP Co." + n, "US", account, "Dsp!23456789",
                account + "@example.com", "18900000041", true,
                Set.of(w.getId()), account + "@example.com", "18900000041"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);

        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("DSP-SKU-" + n);
        p.setBarcode("BC-DSP-" + n);
        p.setName("弃置产品" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        p = productRepository.save(p);

        return new Fx(tid, w, pl.getId(), dl.getId(), c, p);
    }

    private Zone zone(long tid, Warehouse w, String code, Zone.ZoneType type) {
        Zone z = new Zone();
        z.setTenantId(tid);
        z.setWarehouseId(w.getId());
        z.setCode(code);
        z.setType(type);
        z.setEnabled(true);
        return zoneRepository.save(z);
    }

    private Location location(long tid, Zone z, String code) {
        Location l = new Location();
        l.setTenantId(tid);
        l.setZoneId(z.getId());
        l.setCode(code);
        l.setEnabled(true);
        l.setSystemVirtual(false);
        return locationRepository.save(l);
    }

    private Inventory putaway(Fx fx, long locationId, Inventory.Quality quality, int qty, String docNo) {
        return inventoryService.putaway(fx.tenantId(), new InventoryService.PutawayCommand(
                fx.customer().getId(), fx.wh().getId(), fx.product().getId(), locationId,
                LocalDate.now(TZ), null, quality, qty, "TEST", docNo), OP);
    }

    @Test
    void disposal_requestApprove_defectiveDisposeReachableViaRest() throws Exception {
        Fx fx = scenario();
        Inventory row = putaway(fx, fx.defectiveLocationId(), Inventory.Quality.DEFECTIVE, 5, "PA-DSP-1");

        // 未二次确认 → 400 原文透出
        mockMvc.perform(post("/api/wms/inventory/defective-disposals").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"qty\":2,\"destination\":\"废弃物处理\",\"confirmed\":false}"
                                .formatted(row.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("二次确认")));

        // 确认申请 → 待审批
        MvcResult created = mockMvc.perform(post("/api/wms/inventory/defective-disposals")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"qty\":2,\"destination\":\"废弃物处理\",\"remark\":\"外箱破损污染\",\"confirmed\":true}"
                                .formatted(row.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.docNo", startsWith("DSP")))
                .andExpect(jsonPath("$.data.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.data.destination").value("废弃物处理"))
                .andReturn();
        JsonNode data = objectMapper.readTree(created.getResponse().getContentAsString()).path("data");
        long disposalId = data.path("id").asLong();
        String disposalDocNo = data.path("docNo").asText();

        // 待审批队列回查（弃置单列表 status 筛选）
        mockMvc.perform(get("/api/wms/inventory/defective-disposals").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.wh().getId()))
                        .param("status", "PENDING_APPROVAL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].id").value(disposalId));

        // 审批执行 → EXECUTED + 费用单号回填
        mockMvc.perform(post("/api/wms/inventory/defective-disposals/" + disposalId + "/approve")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("EXECUTED"))
                .andExpect(jsonPath("$.data.feeDocNo", notNullValue()))
                .andExpect(jsonPath("$.data.executedAt", notNullValue()));

        // DEFECTIVE_DISPOSE 流水经既有 transactions 端点回查（TC-WP03-011 末腿）
        mockMvc.perform(get("/api/wms/inventory/transactions").header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.wh().getId()))
                        .param("type", "DEFECTIVE_DISPOSE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].docNo").value(disposalDocNo))
                .andExpect(jsonPath("$.data.items[0].deltaTotal").value(-2));

        // 次品库存 5 → 3（库存汇总分质量字段）
        mockMvc.perform(get("/api/wms/inventory/stock").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("warehouseId", String.valueOf(fx.wh().getId()))
                        .param("productId", String.valueOf(fx.product().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defectiveTotal").value(3))
                .andExpect(jsonPath("$.data.defectiveAvailable").value(3));
    }

    /** 处置状态配置面（D0010 数据化）：首访列表含三内置态；自定义状态可经 REST 新增并回列。
     * 异常件处置数据驱动化包起配置集分两面（scope）：本例按 RETURN_LINE 面断言，
     * 异常件面四内置态另行断言（无 scope 参数时列表含两面全部状态）。 */
    @Test
    void dispositionStates_seededAndCustomCreatable() throws Exception {
        Fx fx = scenario();

        mockMvc.perform(get("/api/wms/disposition-states").header("X-Tenant-Id", fx.tenantId())
                        .param("scope", "RETURN_LINE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)))
                .andExpect(jsonPath("$.data[0].code").value("BRAND_NEW"))
                .andExpect(jsonPath("$.data[1].code").value("REPAIR_RETURN"))
                .andExpect(jsonPath("$.data[1].billingAction").value("REPAIR_QTY"))
                .andExpect(jsonPath("$.data[2].code").value("DISPOSE"))
                .andExpect(jsonPath("$.data[2].billingAction").value("DISPOSED_QTY"));

        // 异常件面（EXCEPTION_PARCEL）四内置态：承接旧异常件处置枚举四值，计费标识为空
        mockMvc.perform(get("/api/wms/disposition-states").header("X-Tenant-Id", fx.tenantId())
                        .param("scope", "EXCEPTION_PARCEL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(4)))
                .andExpect(jsonPath("$.data[0].code").value("EXC_TO_DEFECTIVE"))
                .andExpect(jsonPath("$.data[0].scope").value("EXCEPTION_PARCEL"))
                .andExpect(jsonPath("$.data[1].code").value("EXC_RETURNED"))
                .andExpect(jsonPath("$.data[2].code").value("EXC_DISPOSE"))
                .andExpect(jsonPath("$.data[3].code").value("EXC_RESTORED"))
                .andExpect(jsonPath("$.data[3].actionType").value("RESTORE"));

        mockMvc.perform(post("/api/wms/disposition-states").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"GRADE_B_STOCK\",\"name\":\"B 级品入库\",\"actionType\":\"PUTAWAY_DEFECTIVE\",\"targetPart\":\"DEFECTIVE\",\"billingAction\":\"GRADE_B_QTY\",\"destinationRequired\":false,\"sortOrder\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.code").value("GRADE_B_STOCK"))
                .andExpect(jsonPath("$.data.builtIn").value(false));

        mockMvc.perform(get("/api/wms/disposition-states").header("X-Tenant-Id", fx.tenantId())
                        .param("scope", "RETURN_LINE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(4)));

        // 代码重复 → 400
        mockMvc.perform(post("/api/wms/disposition-states").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"GRADE_B_STOCK\",\"name\":\"重复\",\"actionType\":\"PUTAWAY_DEFECTIVE\",\"targetPart\":\"DEFECTIVE\",\"sortOrder\":11}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void disposal_positiveRowRejected_andRejectKeepsStock() throws Exception {
        Fx fx = scenario();
        Inventory posRow = putaway(fx, fx.positiveLocationId(), Inventory.Quality.POSITIVE, 3, "PA-DSP-2");
        Inventory defRow = putaway(fx, fx.defectiveLocationId(), Inventory.Quality.DEFECTIVE, 2, "PA-DSP-3");

        // 正品行不可走弃置单（400 原文）
        mockMvc.perform(post("/api/wms/inventory/defective-disposals").header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"qty\":1,\"destination\":\"废弃物处理\",\"confirmed\":true}"
                                .formatted(posRow.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("仅次品库存可弃置")));

        // 驳回路径：申请 → 驳回 → 库存不动
        MvcResult created = mockMvc.perform(post("/api/wms/inventory/defective-disposals")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":%d,\"qty\":2,\"destination\":\"废弃物处理\",\"confirmed\":true}"
                                .formatted(defRow.getId())))
                .andExpect(status().isOk())
                .andReturn();
        long disposalId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        mockMvc.perform(post("/api/wms/inventory/defective-disposals/" + disposalId + "/reject")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));

        mockMvc.perform(get("/api/wms/inventory/stock").header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customer().getId()))
                        .param("warehouseId", String.valueOf(fx.wh().getId()))
                        .param("productId", String.valueOf(fx.product().getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defectiveTotal").value(2));

        // 已驳回单重复审批 → 409
        mockMvc.perform(post("/api/wms/inventory/defective-disposals/" + disposalId + "/approve")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isConflict());
    }
}
