package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.OmsAccountService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖三十八轮（登记未做项整包）：① PDA bind-token 列表/撤销面（OMP 列
 * 未过期未使用元数据不回显明文/哈希、撤销即失效、审计）；② PDA 权限
 * 节点补齐（OMP 系统设置下 PDA设备管理增量、既有 1,275 节点代码不
 * renumber）；③ 工单附件容量呈现 summary（三端 count/总字节/上限/
 * 剩余）。TDD 先红后绿。
 */
@AutoConfigureMockMvc
class DeepSweep38Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d38-op";
    private final ObjectMapper json = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired OmsAccountService omsAccountService;
    @Autowired PermissionCatalog catalog;

    private long tenant() {
        return 990_380_000L + SEQ.incrementAndGet();
    }

    private JsonNode call(MockHttpServletRequestBuilder req, long tid) throws Exception {
        String resp = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(resp);
    }

    private JsonNode callErr(MockHttpServletRequestBuilder req, long tid) throws Exception {
        String resp = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(resp);
    }

    private Warehouse warehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code + "仓");
        w.setCurrency("USD");
        w.setTimezone("UTC");
        w.setCreatedBy(OP);
        w.setUpdatedBy(OP);
        return warehouseRepository.save(w);
    }

    @Test
    void bindTokenListAndRevoke() throws Exception {
        long tid = tenant();
        Warehouse wh = warehouse(tid, "D38WH01");
        JsonNode issued = call(post("/api/omp/pda/bind-tokens")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"warehouseId\":" + wh.getId() + "}"), tid);
        String plain = issued.path("data").path("bindToken").asText();
        assertFalse(plain.isBlank());
        JsonNode issued2 = call(post("/api/omp/pda/bind-tokens")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"warehouseId\":" + wh.getId() + "}"), tid);
        String plain2 = issued2.path("data").path("bindToken").asText();

        // 列表：两枚 ACTIVE 元数据，不回明文/哈希
        JsonNode list = call(get("/api/omp/pda/bind-tokens")
                .param("warehouseId", String.valueOf(wh.getId())), tid);
        JsonNode items = list.path("data").path("items");
        assertEquals(2, list.path("data").path("total").asLong(), list.toString());
        assertEquals(2, items.size());
        for (JsonNode it : items) {
            assertEquals("ACTIVE", it.path("status").asText());
            assertEquals(wh.getId(), it.path("warehouseId").asLong());
            assertTrue(it.path("expiresAt").isTextual());
            assertFalse(it.has("bindToken"), "列表永不回显明文");
            assertFalse(it.has("tokenHash"), "列表永不回显哈希");
        }
        long revokeId = items.get(0).path("id").asLong();
        String revokedPlain = null;
        // items 按 id 倒序，第一枚对应第二次签发
        revokedPlain = plain2;

        // 他租户撤销 404 不泄露
        long otherTid = tenant();
        assertEquals("NOT_FOUND", callErr(post("/api/omp/pda/bind-tokens/" + revokeId + "/revoke"),
                otherTid).path("code").asText());

        // 撤销即失效：注册被拒；重复撤销幂等回 REVOKED
        JsonNode revoked = call(post("/api/omp/pda/bind-tokens/" + revokeId + "/revoke"), tid);
        assertEquals("REVOKED", revoked.path("data").path("status").asText());
        assertTrue(revoked.path("data").path("revokedAt").isTextual());
        JsonNode reg = callErr(post("/api/wms/pda/devices/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"bindToken\":\"" + revokedPlain
                        + "\",\"deviceSerial\":\"SN-D38-1\",\"vendor\":\"UROVO\","
                        + "\"model\":\"DT50\",\"appVersion\":\"1.0.0\"}"), tid);
        assertTrue(!"0".equals(reg.path("code").asText()), reg.toString());
        JsonNode again = call(post("/api/omp/pda/bind-tokens/" + revokeId + "/revoke"), tid);
        assertEquals("REVOKED", again.path("data").path("status").asText());

        // 默认列表只列 ACTIVE；status=REVOKED 可查撤销件
        JsonNode active = call(get("/api/omp/pda/bind-tokens"), tid);
        assertEquals(1, active.path("data").path("total").asLong(), active.toString());
        JsonNode revokedList = call(get("/api/omp/pda/bind-tokens").param("status", "REVOKED"), tid);
        assertEquals(1, revokedList.path("data").path("total").asLong(), revokedList.toString());

        // 未撤销令牌仍可注册；消费后撤销明示拒绝
        JsonNode ok = call(post("/api/wms/pda/devices/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"bindToken\":\"" + plain
                        + "\",\"deviceSerial\":\"SN-D38-2\",\"vendor\":\"UROVO\","
                        + "\"model\":\"DT50\",\"appVersion\":\"1.0.0\"}"), tid);
        assertTrue(ok.path("data").path("deviceId").asLong() > 0);
        JsonNode consumed = call(get("/api/omp/pda/bind-tokens").param("status", "CONSUMED"), tid);
        assertEquals(1, consumed.path("data").path("total").asLong(), consumed.toString());
        long consumedId = consumed.path("data").path("items").get(0).path("id").asLong();
        JsonNode badRevoke = callErr(post("/api/omp/pda/bind-tokens/" + consumedId + "/revoke"), tid);
        assertTrue(!"0".equals(badRevoke.path("code").asText()), badRevoke.toString());
    }

    @Test
    void pdaPermissionNodesAppendedWithoutRenumbering() {
        // 既有 1,275 节点 + OMP PDA设备管理增量 7（二级1+按钮6）= 1,282
        assertEquals(425, catalog.count(PermissionCatalog.Tree.OMP));
        assertEquals(509, catalog.count(PermissionCatalog.Tree.WMS));
        assertEquals(348, catalog.count(PermissionCatalog.Tree.OMS));
        assertEquals(1282, catalog.totalCount());
        PermissionCatalog.Node node = catalog.findByPath(
                PermissionCatalog.Tree.OMP, "系统设置", "PDA设备管理");
        assertTrue(node != null, "OMP 系统设置/PDA设备管理 节点应在位");
        assertEquals(6, catalog.children(node.code()).size());
        // 既有节点代码不 renumber：系统设置既有末位二级与后续一级代码不变
        assertEquals("汇率管理", catalog.findByPath(
                PermissionCatalog.Tree.OMP, "系统设置", "汇率管理").name());
        assertTrue(catalog.node("OMP-8") != null);
        assertEquals("物流价格", catalog.node("OMP-8").name());
        // WMS PDA 子树（领星实测）维持
        assertTrue(catalog.findByPath(PermissionCatalog.Tree.WMS, "PDA", "收货") != null);
    }

    @Test
    void ticketAttachmentSummary() throws Exception {
        long tid = tenant();
        Warehouse wh = warehouse(tid, "D38WH02");
        Customer cust = new Customer();
        cust.setTenantId(tid);
        cust.setCode("D38CUST1");
        cust.setName("D38客户");
        cust.setAdminAccount("d38cust-admin");
        cust.setStatus(Customer.Status.ACTIVE);
        cust.setCreatedBy(OP);
        cust.setUpdatedBy(OP);
        cust = customerRepository.save(cust);
        omsAccountService.createAdminAccount(tid, cust.getId(), "d38cust", "D38!23456789", null, null);
        JsonNode created = call(post("/api/oms/tickets").param("account", "d38cust")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"附件容量工单\",\"warehouseId\":" + wh.getId() + "}"), tid);
        long ticketId = created.path("data").path("id").asLong();

        JsonNode empty = call(get("/api/omp/tickets/" + ticketId + "/attachments/summary"), tid);
        assertEquals(0, empty.path("data").path("count").asLong(), empty.toString());
        assertEquals(0, empty.path("data").path("totalSizeBytes").asLong());
        assertEquals(10, empty.path("data").path("maxCount").asLong());
        assertEquals(10, empty.path("data").path("remainingCount").asLong());
        assertTrue(empty.path("data").path("maxFileSizeBytes").asLong() > 0);

        byte[] pdf = "%PDF-1.4 d38 evidence".getBytes(StandardCharsets.UTF_8);
        call(multipart("/api/oms/tickets/" + ticketId + "/attachments")
                .file(new MockMultipartFile("file", "evidence.pdf", "application/pdf", pdf))
                .param("account", "d38cust"), tid);

        JsonNode summary = call(get("/api/oms/tickets/" + ticketId + "/attachments/summary")
                .param("account", "d38cust"), tid);
        assertEquals(1, summary.path("data").path("count").asLong(), summary.toString());
        assertEquals(pdf.length, summary.path("data").path("totalSizeBytes").asLong());
        assertEquals(9, summary.path("data").path("remainingCount").asLong());

        JsonNode wmsSummary = call(get("/api/wms/tickets/" + ticketId + "/attachments/summary")
                .param("warehouseId", String.valueOf(wh.getId())), tid);
        assertEquals(1, wmsSummary.path("data").path("count").asLong());
    }
}
