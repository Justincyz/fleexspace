package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.platform.permission.MenuCatalog;
import com.fleexspace.platform.permission.PermissionCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖三十九轮：① menu-catalog 补 PDA 设备管理菜单行（OMP-7.12 对齐，
 * 基线 165→166，授权装配/锁藏口径与既有菜单一致）；② 公告附件容量
 * summary 与工单附件同形补齐（OMP/OMS count/总字节/上限/剩余，
 * OMS 不可见统一 404）。TDD 先红后绿。
 */
@AutoConfigureMockMvc
class DeepSweep39Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final byte[] PDF = "%PDF-1.7\n%fleex-test\n".getBytes(StandardCharsets.UTF_8);
    private final ObjectMapper json = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired MenuCatalog menuCatalog;

    @Test
    void menuCatalog_pdaDevicesRowAlignedWithOmp712() {
        MenuCatalog.Node node = menuCatalog.node("omp.system.pda-devices");
        assertNotNull(node, "PDA设备管理菜单行必须入目录");
        assertEquals("omp.system", node.parentCode());
        assertEquals("PDA设备管理", node.title());
        assertEquals("/tools/pda-devices", node.path());
        assertEquals("OMP-7.12", node.catalogCode());
        assertFalse(node.locked(), "PDA设备管理非套餐锁定项");
        assertEquals(166, menuCatalog.totalCount());
        // 授权装配：授予 OMP-7.12 可见、未授予不可见、授予父级 OMP-7 同链覆盖可见
        assertTrue(visible(Set.of("OMP-7.12")));
        assertFalse(visible(Set.of("OMP-7.11")));
        assertTrue(visible(Set.of("OMP-7")));
    }

    private boolean visible(Set<String> granted) {
        return menuCatalog.filterMenus(PermissionCatalog.Tree.OMP, granted).stream()
                .flatMap(g -> g.children().stream())
                .anyMatch(c -> c.node().code().equals("omp.system.pda-devices"));
    }

    @Test
    void announcementAttachmentSummary_ompAndOmsScoped() throws Exception {
        long tid = 990_390_000L + SEQ.incrementAndGet();
        String resp = mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"summary公告\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long id = json.readTree(resp).path("data").path("id").asLong();
        mockMvc.perform(multipart("/api/omp/announcements/" + id + "/attachments")
                        .file(new MockMultipartFile("file", "a.pdf", "application/octet-stream", PDF))
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk());

        JsonNode omp = getJson("/api/omp/announcements/" + id + "/attachments/summary", tid, null);
        assertEquals(1, omp.path("count").asLong());
        assertEquals(PDF.length, omp.path("totalSizeBytes").asLong());
        assertEquals(10, omp.path("maxCount").asInt());
        assertEquals(10L * 1024 * 1024, omp.path("maxFileSizeBytes").asLong());
        assertEquals(9, omp.path("remainingCount").asInt());

        // 草稿期 OMS 不可见：summary 与下载同口径统一 404 不泄露存在性
        mockMvc.perform(get("/api/oms/announcements/" + id + "/attachments/summary")
                        .header("X-Tenant-Id", tid).param("account", "nobody"))
                .andExpect(status().isNotFound());
        // 他租户 OMP 404
        mockMvc.perform(get("/api/omp/announcements/" + id + "/attachments/summary")
                        .header("X-Tenant-Id", tid + 999))
                .andExpect(status().isNotFound());
    }

    private JsonNode getJson(String url, long tid, String account) throws Exception {
        var req = get(url).header("X-Tenant-Id", tid);
        if (account != null) {
            req = req.param("account", account);
        }
        String resp = mockMvc.perform(req).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(resp).path("data");
    }
}
