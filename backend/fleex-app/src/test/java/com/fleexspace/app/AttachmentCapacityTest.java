package com.fleexspace.app;

import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 附件卷租户容量水位（D0014）：阈值 100 字节、80% 告警——上传达水位
 * 巡检落审计告警且去重、超限拒新上传、状态面呈现已用/阈值/等级。
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "fleex.announcement.attachment.tenant-capacity-bytes=100",
        "fleex.announcement.attachment.capacity-warn-ratio=0.8"})
class AttachmentCapacityTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired AuditLogRepository auditLogRepository;

    private static byte[] pdf(int size) {
        String head = "%PDF-1.7\n";
        return (head + "x".repeat(Math.max(0, size - head.length())))
                .getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void warnPatrolDedupAndExceededBlocksUpload() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-ANNCAP-" + n, "容量租户" + n, "5PAE").getId();
        String resp = mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"容量公告\",\"contentHtml\":\"<p>x</p>\","
                                + "\"audience\":\"ALL\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long id = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(resp).path("data").path("id").asLong();

        // 85 字节：达 80% 水位未超限，上传放行
        mockMvc.perform(multipart("/api/omp/announcements/" + id + "/attachments")
                        .file(new MockMultipartFile("file", "a.pdf",
                                "application/octet-stream", pdf(85)))
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/omp/announcements/attachment-capacity")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.usedBytes").value(85))
                .andExpect(jsonPath("$.data.limitBytes").value(100))
                .andExpect(jsonPath("$.data.level").value("WARN"))
                .andExpect(jsonPath("$.data.uploadBlocked").value(false));

        // 巡检落告警 + 二次去重
        mockMvc.perform(post("/api/omp/announcements/attachment-capacity/patrol")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.alertRaised").value(true));
        mockMvc.perform(post("/api/omp/announcements/attachment-capacity/patrol")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.alertRaised").value(false));
        assertEquals(1, auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(
                tid, "ANNOUNCEMENT_ATTACHMENT_CAPACITY_ALERT").size());

        // 再传 20 字节将超 100：存后复检拒收，不落行
        mockMvc.perform(multipart("/api/omp/announcements/" + id + "/attachments")
                        .file(new MockMultipartFile("file", "b.pdf",
                                "application/octet-stream", pdf(20)))
                        .header("X-Tenant-Id", tid))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(get("/api/omp/announcements/attachment-capacity")
                        .header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data.usedBytes").value(85));
    }
}
