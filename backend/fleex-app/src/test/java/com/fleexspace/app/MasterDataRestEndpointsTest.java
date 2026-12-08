package com.fleexspace.app;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.service.TenantService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 主数据 REST 面补齐包·REST 级（B9 缺口①~⑤ + B8 观察项 41.7）：
 * ① 产品管理动作面——OMS 改/删/废弃/组合/展开/入库可选 + OMP 审核通过/驳回
 * （TC-WP02-003/004/005 未达腿）；② 箱型全动作（TC-WP02-008）；
 * ③ 店铺全动作 + 来源维度（TC-WP02-010 / TC-WP01-016，credentialRef 掩码回读）；
 * ④ 仓库业务下拉 + 库区/库位删除 + 业务可选库位（TC-WP02-001/009 未达腿）；
 * ⑤ 客户 API Key 查询面（TC-WP02-002，secret 只出长度/掩码）；
 * ⑥ 建员工响应收口（不得含 passwordHash）。
 * 造景走服务层/仓储，断言只走 REST。
 */
@AutoConfigureMockMvc
class MasterDataRestEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "md-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    WarehouseService warehouseService;
    @Autowired
    InventoryService inventoryService;

    private record Fx(long tenantId, Customer reviewCustomer, Customer exemptCustomer, Customer otherCustomer) {
    }

    private Customer newCustomer(long tid, String account, boolean reviewExempt) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "客户-" + account, "Co.", "US", account, "Init#9kQ2x",
                account + "@example.com", "13800016666", reviewExempt, Set.of(),
                account + "@example.com", "13800016666"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private Fx fixture() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-MD-" + n, "主数据租户" + n, "5PAE").getId();
        return new Fx(tid,
                newCustomer(tid, "mdreview" + n, false),
                newCustomer(tid, "mdexempt" + n, true),
                newCustomer(tid, "mdother" + n, true));
    }

    private String productBody(String sku, String name) {
        return """
                {"sku":"%s","barcode":"BC-%s","name":"%s","lengthCm":10,"widthCm":8,"heightCm":6,
                 "weightKg":0.5,"declaredPrice":9.99,"origin":"CN","type":"普通"}
                """.formatted(sku, sku, name);
    }

    private long createProductViaRest(long tid, Customer customer, String sku) throws Exception {
        String resp = mockMvc.perform(post("/api/oms/products")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(customer.getId()))
                        .param("account", customer.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody(sku, "产品" + sku)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(resp, "$.data.id")).longValue();
    }

    // ---------------------------------------------------------- ① 产品动作面

    @Test
    void productActions_reviewFlow_update_retire_delete_combo() throws Exception {
        Fx f = fixture();
        long tid = f.tenantId();
        Customer review = f.reviewCustomer();

        // 非免审客户建品 → 待审核；入库可选面不含待审核品
        long pendingId = createProductViaRest(tid, review, "MD-PEND-1");
        mockMvc.perform(get("/api/oms/products/approvable-for-inbound")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        // OMP 驳回：原因回显于 OMS 列表；空原因 400
        mockMvc.perform(post("/api/omp/products/" + pendingId + "/reject")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/omp/products/" + pendingId + "/reject")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"尺寸与实物不符\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"))
                .andExpect(jsonPath("$.data.reviewReason").value("尺寸与实物不符"));
        // 已驳回不可再审核通过（409 状态流转）
        mockMvc.perform(post("/api/omp/products/" + pendingId + "/approve")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"));

        // 审核通过路径：新待审核品 → OMP 通过 → 入库可选面出现
        long approveId = createProductViaRest(tid, review, "MD-APPR-1");
        mockMvc.perform(post("/api/omp/products/" + approveId + "/approve")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
        mockMvc.perform(get("/api/oms/products/approvable-for-inbound")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].sku").value("MD-APPR-1"));

        // 改码：撞同客户已有 SKU → 409 DUPLICATE_CODE；改名放行
        mockMvc.perform(put("/api/oms/products/" + approveId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId()))
                        .param("account", review.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody("MD-PEND-1", "撞码")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));
        mockMvc.perform(put("/api/oms/products/" + approveId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId()))
                        .param("account", review.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody("MD-APPR-1", "改名后")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("改名后"));

        // 跨客户动作 → 404 不泄露
        mockMvc.perform(put("/api/oms/products/" + approveId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(f.otherCustomer().getId()))
                        .param("account", f.otherCustomer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(productBody("MD-APPR-1", "越权改")))
                .andExpect(status().isNotFound());

        // 废弃 → 退出入库可选面；恢复 → 回归
        mockMvc.perform(post("/api/oms/products/" + approveId + "/retire")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId()))
                        .param("account", review.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"retired\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.retired").value(true));
        mockMvc.perform(get("/api/oms/products/approvable-for-inbound")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId())))
                .andExpect(jsonPath("$.data", hasSize(0)));
        mockMvc.perform(post("/api/oms/products/" + approveId + "/retire")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId()))
                        .param("account", review.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"retired\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.retired").value(false));

        // 删除：未引用物理删除；被库存引用拦截（400 + 仅可废弃原文）
        mockMvc.perform(delete("/api/oms/products/" + pendingId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId()))
                        .param("account", review.getAdminAccount()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/oms/products")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId())))
                .andExpect(jsonPath("$.data", hasSize(1)));

        int n = SEQ.incrementAndGet();
        Warehouse w = warehouseService.createWarehouse(tid, "MDWH-" + n, "产品仓", "USD", "UTC", null, OP);
        Zone zone = warehouseService.createZone(tid, w.getId(), "ZQ", Zone.ZoneType.POSITIVE, OP);
        Location loc = warehouseService.createLocation(tid, zone.getId(), "KW", false, OP);
        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                review.getId(), w.getId(), approveId, loc.getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 3, "INBOUND", "IN-MD-" + n), OP);
        mockMvc.perform(delete("/api/oms/products/" + approveId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(review.getId()))
                        .param("account", review.getAdminAccount()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("仅可废弃")));
    }

    @Test
    void comboProduct_createAndExpand_viaRest() throws Exception {
        Fx f = fixture();
        long tid = f.tenantId();
        Customer exempt = f.exemptCustomer();
        long c1 = createProductViaRest(tid, exempt, "MD-C1");
        long c2 = createProductViaRest(tid, exempt, "MD-C2");

        String comboBody = """
                {"sku":"MD-COMBO","barcode":"BC-MD-COMBO","name":"组合装","lengthCm":20,"widthCm":15,
                 "heightCm":10,"weightKg":1.2,"declaredPrice":29.99,"origin":"CN","type":"组合",
                 "components":[{"componentProductId":%d,"qtyPerCombo":2},{"componentProductId":%d,"qtyPerCombo":3}]}
                """.formatted(c1, c2);
        String resp = mockMvc.perform(post("/api/oms/products/combo")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(exempt.getId()))
                        .param("account", exempt.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(comboBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("COMBO"))
                .andReturn().getResponse().getContentAsString();
        long comboId = ((Number) JsonPath.read(resp, "$.data.id")).longValue();

        // 展开：3 件组合 → 子件 6 / 9
        String expandResp = mockMvc.perform(get("/api/oms/products/" + comboId + "/expand")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(exempt.getId()))
                        .param("qty", "3"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(
                        ((Number) JsonPath.read(expandResp, "$.data['" + c1 + "']")).intValue()).isEqualTo(6);
        org.assertj.core.api.Assertions.assertThat(
                        ((Number) JsonPath.read(expandResp, "$.data['" + c2 + "']")).intValue()).isEqualTo(9);

        // 普通产品恒等展开；跨客户展开 404
        String selfResp = mockMvc.perform(get("/api/oms/products/" + c1 + "/expand")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(exempt.getId()))
                        .param("qty", "5"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(
                        ((Number) JsonPath.read(selfResp, "$.data['" + c1 + "']")).intValue()).isEqualTo(5);
        mockMvc.perform(get("/api/oms/products/" + comboId + "/expand")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(f.otherCustomer().getId()))
                        .param("qty", "1"))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------- ② 箱型

    @Test
    void boxType_fullCrud_viaRest() throws Exception {
        Fx f = fixture();
        long tid = f.tenantId();
        Customer c = f.exemptCustomer();
        String createBody = """
                {"barcode":"MDBX-1","name":"标准箱","lengthCm":40,"widthCm":30,"heightCm":20,"weightKg":1.2}
                """;
        String resp = mockMvc.perform(post("/api/oms/box-types")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId()))
                        .param("account", c.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.barcode").value("MDBX-1"))
                .andReturn().getResponse().getContentAsString();
        long boxId = ((Number) JsonPath.read(resp, "$.data.id")).longValue();

        // 客户内条码唯一：撞码 409 + 原文透出
        mockMvc.perform(post("/api/oms/box-types")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId()))
                        .param("account", c.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"))
                .andExpect(jsonPath("$.message").value("箱条码在该客户内已存在: MDBX-1"));

        // 改：改名放行；改条码撞另一箱型条码 409
        mockMvc.perform(post("/api/oms/box-types")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId()))
                        .param("account", c.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"barcode\":\"MDBX-2\",\"name\":\"大箱\",\"lengthCm\":50,\"widthCm\":40,\"heightCm\":30,\"weightKg\":2.0}"))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/oms/box-types/" + boxId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId()))
                        .param("account", c.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"barcode\":\"MDBX-2\",\"name\":\"撞码改\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));
        mockMvc.perform(put("/api/oms/box-types/" + boxId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId()))
                        .param("account", c.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"改名箱\",\"lengthCm\":41,\"widthCm\":31,\"heightCm\":21,\"weightKg\":1.3}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("改名箱"))
                .andExpect(jsonPath("$.data.barcode").value("MDBX-1"));

        // 跨客户改/删 → 404
        mockMvc.perform(put("/api/oms/box-types/" + boxId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(f.otherCustomer().getId()))
                        .param("account", f.otherCustomer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"越权\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/oms/box-types/" + boxId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(f.otherCustomer().getId()))
                        .param("account", f.otherCustomer().getAdminAccount()))
                .andExpect(status().isNotFound());

        // 删除放行（该箱型未被入库单引用）→ 列表归零
        mockMvc.perform(delete("/api/oms/box-types/" + boxId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId()))
                        .param("account", c.getAdminAccount()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/oms/box-types")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId())))
                .andExpect(jsonPath("$.data", hasSize(1)));
    }

    // ---------------------------------------------------------- ③ 店铺 + 来源

    @Test
    void store_fullCrud_shopCodeImmutable_credentialMasked() throws Exception {
        Fx f = fixture();
        long tid = f.tenantId();
        Customer c = f.exemptCustomer();

        mockMvc.perform(post("/api/omp/source-platforms")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"tiktok_shop\",\"name\":\"TikTok Shop\",\"sourceType\":\"PLATFORM\",\"adapterId\":\"tiktok\",\"authorizable\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.code").value("tiktok_shop"));
        mockMvc.perform(post("/api/omp/source-platforms")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"tiktok_shop\",\"name\":\"重复\",\"sourceType\":\"PLATFORM\",\"authorizable\":false}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));
        mockMvc.perform(get("/api/omp/source-platforms")
                        .header("X-Tenant-Id", tid)
                        .param("sourceType", "PLATFORM"))
                .andExpect(jsonPath("$.data", hasSize(1)));
        mockMvc.perform(get("/api/omp/source-platforms")
                        .header("X-Tenant-Id", tid)
                        .param("sourceType", "ERP"))
                .andExpect(jsonPath("$.data", hasSize(0)));

        // 建店：credentialRef 全文不得出现在任何响应中，只出掩码
        String createBody = """
                {"customerId":%d,"sourceCode":"tiktok_shop","shopCode":"SHOP-MD-1","name":"旗舰店",
                 "siteRegion":"US","credentialRef":"vault://store/credential-abcdef123456",
                 "extAttrs":{"sellerId":"S-1"},"inventorySyncEnabled":true}
                """.formatted(c.getId());
        String resp = mockMvc.perform(post("/api/oms/stores")
                        .header("X-Tenant-Id", tid)
                        .param("account", c.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.credentialRefMasked").value("****3456"))
                .andExpect(jsonPath("$.data.credentialRefPresent").value(true))
                .andExpect(content().string(not(containsString("credential-abcdef"))))
                .andReturn().getResponse().getContentAsString();
        long storeId = ((Number) JsonPath.read(resp, "$.data.id")).longValue();

        // 来源不存在 → 404
        mockMvc.perform(post("/api/oms/stores")
                        .header("X-Tenant-Id", tid)
                        .param("account", c.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":" + c.getId() + ",\"sourceCode\":\"nope\",\"shopCode\":\"X\",\"name\":\"X\"}"))
                .andExpect(status().isNotFound());

        // shopCode 不可改：异值 400 IMMUTABLE_FIELD；同值/不携带放行改名
        mockMvc.perform(put("/api/oms/stores/" + storeId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId()))
                        .param("account", c.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"shopCode\":\"SHOP-OTHER\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IMMUTABLE_FIELD"))
                .andExpect(jsonPath("$.message").value(containsString("店铺代码创建后不可改")));
        mockMvc.perform(put("/api/oms/stores/" + storeId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId()))
                        .param("account", c.getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"旗舰店二号\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("旗舰店二号"))
                .andExpect(jsonPath("$.data.shopCode").value("SHOP-MD-1"));

        // 回读面同口径掩码；跨客户 404
        mockMvc.perform(get("/api/oms/stores/" + storeId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId())))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("credential-abcdef"))));
        mockMvc.perform(get("/api/oms/stores/" + storeId)
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(f.otherCustomer().getId())))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/oms/stores")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId())))
                .andExpect(jsonPath("$.data", hasSize(1)));
    }

    // ---------------------------------------------------------- ④ 仓库业务面

    @Test
    void warehouseBusinessSurface_businessList_deleteZoneLocation_businessLocations() throws Exception {
        Fx f = fixture();
        long tid = f.tenantId();
        int n = SEQ.incrementAndGet();

        String resp = mockMvc.perform(post("/api/omp/warehouses")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"MDW-" + n + "\",\"name\":\"业务仓\",\"currency\":\"USD\",\"timezone\":\"UTC\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long warehouseId = ((Number) JsonPath.read(resp, "$.data.id")).longValue();

        // 启用时 OMP/OMS 业务下拉均含
        mockMvc.perform(get("/api/omp/warehouses/business").header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data", hasSize(1)));
        mockMvc.perform(get("/api/oms/warehouses/business").header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data", hasSize(1)));

        // 停用后业务下拉双端均不含；全量列表仍含
        mockMvc.perform(put("/api/omp/warehouses/" + warehouseId)
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/omp/warehouses/business").header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data", hasSize(0)));
        mockMvc.perform(get("/api/oms/warehouses/business").header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data", hasSize(0)));
        mockMvc.perform(get("/api/omp/warehouses").header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data", hasSize(1)));

        // 库区/库位：普通位与虚拟位——业务可选面只出普通位（OMP + WMS 双面）
        String zoneResp = mockMvc.perform(post("/api/omp/warehouses/" + warehouseId + "/zones")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"ZQ\",\"type\":\"POSITIVE\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long zoneId = ((Number) JsonPath.read(zoneResp, "$.data.id")).longValue();
        mockMvc.perform(post("/api/omp/zones/" + zoneId + "/locations")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"A-01\",\"systemVirtual\":false}"))
                .andExpect(status().isOk());
        String vResp = mockMvc.perform(post("/api/omp/zones/" + zoneId + "/locations")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"V-01\",\"systemVirtual\":true}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long virtualLocId = ((Number) JsonPath.read(vResp, "$.data.id")).longValue();

        mockMvc.perform(get("/api/omp/zones/" + zoneId + "/locations/business").header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].code").value("A-01"));
        mockMvc.perform(get("/api/wms/locations/business")
                        .header("X-Tenant-Id", tid)
                        .param("zoneId", String.valueOf(zoneId)))
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].code").value("A-01"));

        // 虚拟库位删除拦截（400 + SYSTEM_OBJECT_PROTECTED 码，统一异常映射口径）；普通区删除放行
        mockMvc.perform(delete("/api/omp/locations/" + virtualLocId).header("X-Tenant-Id", tid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SYSTEM_OBJECT_PROTECTED"));
        String zone2Resp = mockMvc.perform(post("/api/omp/warehouses/" + warehouseId + "/zones")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"ZTMP\",\"type\":\"DEFECTIVE\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long zone2Id = ((Number) JsonPath.read(zone2Resp, "$.data.id")).longValue();
        mockMvc.perform(delete("/api/omp/zones/" + zone2Id).header("X-Tenant-Id", tid))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/omp/warehouses/" + warehouseId + "/zones").header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data", hasSize(1)));
    }

    // ---------------------------------------------------------- ⑤ API Key 查询面

    @Test
    void apiKeys_secretNeverLeavesServer() throws Exception {
        Fx f = fixture();
        long tid = f.tenantId();
        Customer c = f.exemptCustomer();
        String realSecret = customerService.listApiKeys(tid, c.getId()).get(0).getAppSecret();

        mockMvc.perform(get("/api/oms/api-keys")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", String.valueOf(c.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].appKey").value(containsString("AK")))
                .andExpect(jsonPath("$.data[0].appSecretLength").value(realSecret.length()))
                .andExpect(jsonPath("$.data[0].appSecretMasked").value("********"))
                .andExpect(content().string(not(containsString(realSecret))));

        mockMvc.perform(get("/api/oms/api-keys")
                        .header("X-Tenant-Id", tid)
                        .param("customerId", "99999999"))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------- ⑥ 建员工响应收口

    @Test
    void createEmployee_responseHasNoPasswordHash() throws Exception {
        Fx f = fixture();
        mockMvc.perform(post("/api/omp/employees")
                        .header("X-Tenant-Id", f.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"md-emp-1\",\"name\":\"员工一\",\"password\":\"Init#9kQ2x\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value("md-emp-1"))
                .andExpect(jsonPath("$.data.name").value("员工一"))
                .andExpect(content().string(not(containsString("passwordHash"))));
    }
}
