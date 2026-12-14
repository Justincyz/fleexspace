package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.repo.AnnouncementAttachmentRepository;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 公告附件文件体·REST 级（评估 2026-12-13 + Justin 批准本地持久卷首发，
 * 契约 OMP/OMS v1.0.26）：① 草稿上传全链（实际字节/内容类型探测/扫描状态
 * 如实 NOT_SCANNED/READY 可下载）→ 发布复检 → OMS 受众内下载字节一致、
 * 受众外 404、废弃后失权 404、OMP 追溯下载仍可；② 安全腿——改名伪装、
 * 双扩展名、扩展名白名单外、空文件、单个超 10MB、最多 10 个、加密 zip、
 * 非 OOXML 容器 xlsx；③ 状态门——已发布不可上传/移除、草稿移除留痕且
 * 不再呈现、隔离附件阻塞发布；④ 存量元数据行 LEGACY_UNAVAILABLE 呈现
 * downloadable=false 且下载 404；⑤ 权限门——上传/移除须公告编辑或新建
 * （OMP-7.2.3/7.2.6）、追溯下载须公告详情（OMP-7.2.1），无权限令牌 403。
 * 造景走服务层，断言只走 REST（隔离/存量行经仓储造景）。
 */
@AutoConfigureMockMvc
class AnnouncementAttachmentEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OP = "ann-att-test-op";
    private static final String EMP_PW = "Emp#9kQ2xYz";
    private static final byte[] PDF = "%PDF-1.7\n%fleex-test\n".getBytes(StandardCharsets.UTF_8);

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired EmployeeService employeeService;
    @Autowired AuthTokenService authTokenService;
    @Autowired AnnouncementAttachmentRepository attachmentRepository;

    private record Fx(long tid, Customer custA, Customer custB, String accountA, String accountB) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-ANNATT-" + n, "公告附件租户" + n, "5PAE").getId();
        Customer a = newCustomer(tid, n, "A");
        Customer b = newCustomer(tid, n, "B");
        return new Fx(tid, a, b, "annattA" + n, "annattB" + n);
    }

    private Customer newCustomer(long tid, int n, String tag) {
        String account = "annatt" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "公告附件客户" + tag + n, tag + " Co.", "US", account, "Ann!23456789",
                account + "@example.com", "18900000053", true,
                Set.of(), account + "@example.com", "18900000053"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private String tokenWith(long tid, String tag, Set<String> ompPermissions) {
        PlatformRole role = employeeService.createRole(tid, "公告附件角色" + tag, ompPermissions, Set.of());
        Employee e = employeeService.createEmployee(tid, "annatt-" + tag, "员工" + tag, EMP_PW, role.getId());
        return authTokenService.issueForEmployee(tid, e, AuthSession.ClientEnd.OMP, "test").rawToken();
    }

    private long createDraft(long tid, String body) throws Exception {
        String resp = mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data").path("id").asLong();
    }

    private JsonNode uploadOk(long tid, long announcementId, String fileName, byte[] bytes) throws Exception {
        String resp = mockMvc.perform(multipart("/api/omp/announcements/" + announcementId + "/attachments")
                        .file(new MockMultipartFile("file", fileName, "application/octet-stream", bytes))
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    private MockMultipartHttpServletRequestBuilder uploadReq(long tid, long announcementId,
                                                            String fileName, byte[] bytes) {
        MockMultipartHttpServletRequestBuilder req =
                multipart("/api/omp/announcements/" + announcementId + "/attachments")
                        .file(new MockMultipartFile("file", fileName, "application/octet-stream", bytes));
        req.header("X-Tenant-Id", tid);
        return req;
    }

    private static byte[] xlsxBytes() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("xl/workbook.xml"));
            zip.write("<workbook/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    /** 正常 zip 翻中央目录 + 本地头加密位，造加密包形态。 */
    private static byte[] encryptedZipBytes() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("a.txt"));
            zip.write("hello".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        byte[] bytes = out.toByteArray();
        // 本地文件头通用标志在偏移 6；中央目录头通用标志在签名后偏移 8
        bytes[6] |= 0x01;
        for (int i = 0; i + 4 <= bytes.length; i++) {
            if (bytes[i] == 0x50 && bytes[i + 1] == 0x4B && bytes[i + 2] == 0x01 && bytes[i + 3] == 0x02) {
                bytes[i + 8] |= 0x01;
            }
        }
        return bytes;
    }

    @Test
    void uploadPublishDownload_audienceAndDiscardGates() throws Exception {
        Fx fx = scenario();
        long tid = fx.tid();
        long id = createDraft(tid, "{\"title\":\"附件公告\",\"contentHtml\":\"<p>x</p>\","
                + "\"audience\":\"SPECIFIC\",\"targetCustomerIds\":[" + fx.custA().getId() + "]}");

        JsonNode att = uploadOk(tid, id, "截单表.pdf", PDF);
        long attId = att.path("id").asLong();
        assertEquals("READY", att.path("status").asText());
        assertEquals("NOT_SCANNED", att.path("scanStatus").asText());
        assertEquals("application/pdf", att.path("contentType").asText());
        assertEquals(PDF.length, att.path("sizeBytes").asLong());
        assertTrue(att.path("downloadable").asBoolean());
        assertTrue(att.path("storageKey").isMissingNode());

        // 草稿期 OMS 不可见、不可下载
        mockMvc.perform(get("/api/oms/announcements/" + id + "/attachments/" + attId + "/download")
                        .header("X-Tenant-Id", tid).param("account", fx.accountA()))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/omp/announcements/" + id + "/publish").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attachments[0].downloadable").value(true));

        // 受众内下载：字节一致 + 安全头
        byte[] downloaded = mockMvc.perform(
                        get("/api/oms/announcements/" + id + "/attachments/" + attId + "/download")
                                .header("X-Tenant-Id", tid).param("account", fx.accountA()))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(PDF, downloaded);

        // 受众外 404 不泄露
        mockMvc.perform(get("/api/oms/announcements/" + id + "/attachments/" + attId + "/download")
                        .header("X-Tenant-Id", tid).param("account", fx.accountB()))
                .andExpect(status().isNotFound());

        // 已发布不可上传/移除
        mockMvc.perform(uploadReq(tid, id, "b.pdf", PDF))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("只有草稿公告可上传附件，当前: PUBLISHED"));
        mockMvc.perform(delete("/api/omp/announcements/" + id + "/attachments/" + attId)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isConflict());

        // 废弃后 OMS 立即失权，OMP 追溯下载仍可
        mockMvc.perform(post("/api/omp/announcements/" + id + "/discard").header("X-Tenant-Id", tid))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/oms/announcements/" + id + "/attachments/" + attId + "/download")
                        .header("X-Tenant-Id", tid).param("account", fx.accountA()))
                .andExpect(status().isNotFound());
        byte[] trace = mockMvc.perform(
                        get("/api/omp/announcements/" + id + "/attachments/" + attId + "/download")
                                .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(PDF, trace);
    }

    @Test
    void uploadValidation_securityLegs() throws Exception {
        Fx fx = scenario();
        long tid = fx.tid();
        long id = createDraft(tid, "{\"title\":\"校验\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}");

        // 改名伪装：pdf 内容改 .png
        mockMvc.perform(uploadReq(tid, id, "fake.png", PDF))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件内容与扩展名不一致（疑似改名伪装）: png"));
        // 双扩展名伪装
        mockMvc.perform(uploadReq(tid, id, "a.exe.pdf", PDF))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件文件名疑似双扩展名伪装: a.exe.pdf"));
        // 白名单外
        mockMvc.perform(uploadReq(tid, id, "a.exe", PDF))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件扩展名不支持: exe"));
        // 空文件
        mockMvc.perform(uploadReq(tid, id, "empty.pdf", new byte[0]))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件文件为空"));
        // 非 OOXML 容器 xlsx（普通 zip 改名）
        ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(zipOut)) {
            zip.putNextEntry(new ZipEntry("a.txt"));
            zip.write(1);
            zip.closeEntry();
        }
        mockMvc.perform(uploadReq(tid, id, "fake.xlsx", zipOut.toByteArray()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message")
                        .value("附件内容与扩展名不一致（非 Office Open XML 容器）: xlsx"));
        // 真 xlsx 放行
        JsonNode xlsx = uploadOk(tid, id, "真表.xlsx", xlsxBytes());
        assertEquals("READY", xlsx.path("status").asText());
        // 加密 zip 拒绝
        mockMvc.perform(uploadReq(tid, id, "secret.zip", encryptedZipBytes()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("加密压缩包无法完整扫描，首发不支持: zip"));
        // 单个超 10MB（实际字节）
        byte[] big = new byte[10 * 1024 * 1024 + 1];
        System.arraycopy(PDF, 0, big, 0, PDF.length);
        mockMvc.perform(uploadReq(tid, id, "big.pdf", big))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件大小超过上限 10MB: big.pdf"));
    }

    @Test
    void countLimit_removeDraft_quarantineBlocksPublish_legacyUnavailable() throws Exception {
        Fx fx = scenario();
        long tid = fx.tid();
        long id = createDraft(tid, "{\"title\":\"上限\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}");
        long firstAtt = -1;
        for (int i = 0; i < 10; i++) {
            JsonNode att = uploadOk(tid, id, "f" + i + ".pdf", PDF);
            if (i == 0) {
                firstAtt = att.path("id").asLong();
            }
        }
        mockMvc.perform(uploadReq(tid, id, "f10.pdf", PDF))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件最多 10 个"));

        // 草稿移除：留痕 REMOVED、清单不再呈现、腾出名额可再传
        mockMvc.perform(delete("/api/omp/announcements/" + id + "/attachments/" + firstAtt)
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REMOVED"))
                .andExpect(jsonPath("$.data.downloadable").value(false));
        mockMvc.perform(get("/api/omp/announcements/" + id).header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attachments.length()").value(9));
        uploadOk(tid, id, "again.pdf", PDF);

        // 隔离附件阻塞发布（仓储造景扫描命中行；独立草稿避开数量上限先拦）
        long quarantineDraft = createDraft(tid,
                "{\"title\":\"隔离\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}");
        AnnouncementAttachment quarantined = new AnnouncementAttachment();
        quarantined.setTenantId(tid);
        quarantined.setAnnouncementId(quarantineDraft);
        quarantined.setSortOrder(99);
        quarantined.setFileName("evil.pdf");
        quarantined.setExtension("pdf");
        quarantined.setSizeBytes(10);
        quarantined.setStatus(AnnouncementAttachment.Status.QUARANTINED);
        quarantined.setScanStatus(AnnouncementAttachment.ScanStatus.INFECTED);
        quarantined.setScanDetail("test");
        attachmentRepository.save(quarantined);
        mockMvc.perform(post("/api/omp/announcements/" + quarantineDraft + "/publish")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件扫描未通过，不可发布: evil.pdf"));

        // 存量元数据行：呈现 downloadable=false、下载 404、不阻塞发布
        long legacyDraft = createDraft(tid,
                "{\"title\":\"存量\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}");
        AnnouncementAttachment legacy = new AnnouncementAttachment();
        legacy.setTenantId(tid);
        legacy.setAnnouncementId(legacyDraft);
        legacy.setSortOrder(0);
        legacy.setFileName("旧附件.pdf");
        legacy.setExtension("pdf");
        legacy.setSizeBytes(2048);
        legacy.setStatus(AnnouncementAttachment.Status.LEGACY_UNAVAILABLE);
        legacy.setScanStatus(AnnouncementAttachment.ScanStatus.NOT_SCANNED);
        long legacyId = attachmentRepository.save(legacy).getId();
        mockMvc.perform(post("/api/omp/announcements/" + legacyDraft + "/publish")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attachments[0].status").value("LEGACY_UNAVAILABLE"))
                .andExpect(jsonPath("$.data.attachments[0].downloadable").value(false));
        mockMvc.perform(get("/api/oms/announcements/" + legacyDraft
                        + "/attachments/" + legacyId + "/download")
                        .header("X-Tenant-Id", tid).param("account", fx.accountA()))
                .andExpect(status().isNotFound());
    }

    @Test
    void permissionGates_uploadRemoveDownload() throws Exception {
        Fx fx = scenario();
        long tid = fx.tid();
        long id = createDraft(tid, "{\"title\":\"权限\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}");
        String noPerm = tokenWith(tid, "noperm" + tid, Set.of("OMP-1.1"));
        String editor = tokenWith(tid, "editor" + tid, Set.of("OMP-7.2.3"));
        String viewer = tokenWith(tid, "viewer" + tid, Set.of("OMP-7.2.1"));

        mockMvc.perform(uploadReq(tid, id, "a.pdf", PDF)
                        .header("Authorization", "Bearer " + noPerm))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        MockMultipartHttpServletRequestBuilder editorUpload = uploadReq(tid, id, "a.pdf", PDF);
        editorUpload.header("Authorization", "Bearer " + editor);
        String resp = mockMvc.perform(editorUpload).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long attId = MAPPER.readTree(resp).path("data").path("id").asLong();

        // 编辑权限无详情权限：追溯下载 403；详情权限可下载
        mockMvc.perform(get("/api/omp/announcements/" + id + "/attachments/" + attId + "/download")
                        .header("X-Tenant-Id", tid).header("Authorization", "Bearer " + editor))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/omp/announcements/" + id + "/attachments/" + attId + "/download")
                        .header("X-Tenant-Id", tid).header("Authorization", "Bearer " + viewer))
                .andExpect(status().isOk());

        // 无权限移除 403
        mockMvc.perform(delete("/api/omp/announcements/" + id + "/attachments/" + attId)
                        .header("X-Tenant-Id", tid).header("Authorization", "Bearer " + viewer))
                .andExpect(status().isForbidden());
    }
}
