package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.repo.OmsRoleRepository;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 公告模块·REST 级（P0010 / 规格 §10.4，契约 OMP v1.0.22 + OMS v1.0.22）：
 * ① 状态机全腿——草稿可编辑、发布落 publishedAt、已发布编辑被拦原文
 * （ILLEGAL_STATE_TRANSITION「已发布公告不可直接编辑，请废弃后新建」）、重复发布
 * 被拦、草稿可直接废弃、废弃终态（再编辑/再废弃均被拦）、**无删除面**
 * （DELETE 集合与单条均 405）；
 * ② 发布面校验——名称必填 BV 中文原文、指定客户空目标集拦截、目标客户不存在
 * 404、附件规格三腿（扩展名白名单 / 单个 10MB / 最多 10 个）；
 * ③ 受众定界——全部客户全见、指定客户外不可见（列表与弹窗集均然）、草稿与
 * 已废弃不可见、子账号与主账号同见（客户内全账号同见、不做角色过滤）；
 * ④ 弹窗确认——确认回写后退出待确认集（公告区列表仍在）、按账号维度互不
 * 代偿、重复确认幂等、不可见公告确认回 404 不泄露、未知账号 404。
 * 造景走服务层（客户/账号），断言只走 REST。
 */
@AutoConfigureMockMvc
class AnnouncementEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OP = "ann-test-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    OmsAccountService omsAccountService;
    @Autowired
    OmsRoleRepository omsRoleRepository;

    private record Fx(long tenantId, Customer custA, Customer custB, String accountA, String accountB,
                      String subAccountA) {
    }

    private Customer newCustomer(long tid, int n, String tag) {
        String account = "ann" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "公告面客户" + tag + n, tag + " Co.", "US", account, "Ann!23456789",
                account + "@example.com", "18900000051", true,
                Set.of(), account + "@example.com", "18900000051"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-ANN-" + n, "公告面租户" + n, "5PAE").getId();
        Customer custA = newCustomer(tid, n, "A");
        Customer custB = newCustomer(tid, n, "B");
        // 客户 A 子账号（公告客户内全账号同见的钉）：建角色 + 子账号
        OmsRole role = new OmsRole();
        role.setTenantId(tid);
        role.setCustomerId(custA.getId());
        role.setName("公告子账号角色" + n);
        role.setMenuPermissions(Set.of("OMS-2.4"));
        omsRoleRepository.save(role);
        String subAccount = "annsubA" + n;
        omsAccountService.createSubAccount(tid, custA.getId(), subAccount, "Ann!23456789",
                role.getId(), subAccount + "@example.com", "18900000052", true, Set.of());
        return new Fx(tid, custA, custB, "annA" + n, "annB" + n, subAccount);
    }

    private JsonNode create(long tid, String body) throws Exception {
        String resp = mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    private long createAndPublish(long tid, String body) throws Exception {
        long id = create(tid, body).path("id").asLong();
        mockMvc.perform(post("/api/omp/announcements/" + id + "/publish").header("X-Tenant-Id", tid))
                .andExpect(status().isOk());
        return id;
    }

    private JsonNode getJson(String path, long tid) throws Exception {
        String resp = mockMvc.perform(get(path).header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(resp).path("data");
    }

    private static boolean containsId(JsonNode array, long id) {
        for (JsonNode node : array) {
            if (node.path("id").asLong() == id) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------- ① 状态机全腿

    @Test
    void announcement_stateMachine_fullLegs_noDeleteFace() throws Exception {
        Fx fx = scenario();
        long tid = fx.tenantId();

        // 新建草稿：推送系统固定 OMS、附件元数据回读一致、创建人落痕
        JsonNode created = create(tid, """
                {"title":"旺季截单通知","contentHtml":"<p>请注意截单时间</p>","audience":"ALL",
                 "permanent":true,
                 "attachments":[{"fileName":"截单表.xlsx","extension":"xlsx","sizeBytes":2048}]}
                """);
        long id = created.path("id").asLong();
        assertEquals("DRAFT", created.path("status").asText());
        assertEquals("OMS", created.path("pushSystem").asText());
        assertEquals("ALL", created.path("audience").asText());
        assertTrue(created.path("permanent").asBoolean());
        assertEquals(1, created.path("attachments").size());
        assertEquals("截单表.xlsx", created.path("attachments").get(0).path("fileName").asText());
        assertEquals("omp-operator", created.path("createdBy").asText());

        // 草稿可编辑
        mockMvc.perform(put("/api/omp/announcements/" + id).header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"旺季截单通知（更新）\",\"contentHtml\":\"<p>v2</p>\",\"audience\":\"ALL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("旺季截单通知（更新）"))
                .andExpect(jsonPath("$.data.status").value("DRAFT"));

        // 发布：状态翻转 + 发布时间落值
        mockMvc.perform(post("/api/omp/announcements/" + id + "/publish").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.data.publishedAt").isNotEmpty());

        // 已发布不可直接编辑：拦截原文（改内容走废弃 + 新建）
        mockMvc.perform(put("/api/omp/announcements/" + id).header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"改标题\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"))
                .andExpect(jsonPath("$.message").value("已发布公告不可直接编辑，请废弃后新建: " + id));

        // 重复发布被拦
        mockMvc.perform(post("/api/omp/announcements/" + id + "/publish").header("X-Tenant-Id", tid))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"))
                .andExpect(jsonPath("$.message").value("只有草稿公告可发布，当前: PUBLISHED"));

        // 已发布可废弃 → 终态；再编辑/再废弃均被拦
        mockMvc.perform(post("/api/omp/announcements/" + id + "/discard").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISCARDED"));
        mockMvc.perform(put("/api/omp/announcements/" + id).header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("已废弃公告为终态，不可编辑: " + id));
        mockMvc.perform(post("/api/omp/announcements/" + id + "/discard").header("X-Tenant-Id", tid))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("已废弃公告为终态，不可重复废弃: " + id));

        // 草稿可直接废弃
        long draftId = create(tid, "{\"title\":\"草稿直废\",\"contentHtml\":\"<p>d</p>\",\"audience\":\"ALL\"}")
                .path("id").asLong();
        mockMvc.perform(post("/api/omp/announcements/" + draftId + "/discard").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISCARDED"));

        // 无删除面：DELETE 集合与单条均 405（路径有其他方法映射、方法不支持）
        mockMvc.perform(delete("/api/omp/announcements/" + id).header("X-Tenant-Id", tid))
                .andExpect(status().isMethodNotAllowed());
        mockMvc.perform(delete("/api/omp/announcements").header("X-Tenant-Id", tid))
                .andExpect(status().isMethodNotAllowed());
        // 废弃 ≠ 删除：记录仍可回读
        mockMvc.perform(get("/api/omp/announcements/" + id).header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISCARDED"));
    }

    // ---------------------------------------------------------- ② 发布面校验

    @Test
    void announcement_validationLegs() throws Exception {
        Fx fx = scenario();
        long tid = fx.tenantId();

        // 名称必填：BV 中文原文
        mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("公告名称不能为空")));

        // 指定客户但目标集为空：拦截
        mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"定向\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"SPECIFIC\",\"targetCustomerIds\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("指定客户时目标客户集不能为空"));

        // 目标客户不存在：404 客户原文
        mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"定向\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"SPECIFIC\",\"targetCustomerIds\":[999999]}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("客户不存在: 999999"));

        // 附件扩展名白名单外：拦截
        mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"附件\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\",\"attachments\":[{\"fileName\":\"a.exe\",\"extension\":\"exe\",\"sizeBytes\":10}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件扩展名不支持: exe"));

        // 附件单个超 10MB：拦截
        mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"附件\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\",\"attachments\":[{\"fileName\":\"big.pdf\",\"extension\":\"pdf\",\"sizeBytes\":10485761}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件大小超过上限 10MB: big.pdf"));

        // 附件 11 个：拦截
        StringBuilder many = new StringBuilder("{\"title\":\"附件\",\"contentHtml\":\"<p>x</p>\",\"audience\":\"ALL\",\"attachments\":[");
        for (int i = 0; i < 11; i++) {
            if (i > 0) {
                many.append(',');
            }
            many.append("{\"fileName\":\"f").append(i).append(".pdf\",\"extension\":\"pdf\",\"sizeBytes\":1}");
        }
        many.append("]}");
        mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(many.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("附件最多 10 个，当前: 11"));

        // 列表筛选：状态 + 名称关键字
        long p1 = createAndPublish(tid, "{\"title\":\"筛选甲公告\",\"contentHtml\":\"<p>1</p>\",\"audience\":\"ALL\"}");
        create(tid, "{\"title\":\"筛选乙公告\",\"contentHtml\":\"<p>2</p>\",\"audience\":\"ALL\"}");
        JsonNode published = getJson("/api/omp/announcements?status=PUBLISHED", tid);
        assertTrue(containsId(published, p1));
        assertEquals(1, published.size());
        JsonNode byKeyword = getJson("/api/omp/announcements?keyword=乙公告", tid);
        assertEquals(1, byKeyword.size());
        assertEquals("筛选乙公告", byKeyword.get(0).path("title").asText());
    }

    // ---------------------------------------------------------- ③ 受众定界

    @Test
    void announcement_audienceScoping() throws Exception {
        Fx fx = scenario();
        long tid = fx.tenantId();

        long allId = createAndPublish(tid, "{\"title\":\"全员公告\",\"contentHtml\":\"<p>all</p>\",\"audience\":\"ALL\"}");
        long specId = createAndPublish(tid, "{\"title\":\"定向A公告\",\"contentHtml\":\"<p>spec</p>\","
                + "\"audience\":\"SPECIFIC\",\"targetCustomerIds\":[" + fx.custA().getId() + "]}");
        create(tid, "{\"title\":\"未发布草稿\",\"contentHtml\":\"<p>d</p>\",\"audience\":\"ALL\"}");

        // 全部客户：A、B 均可见两条中的全员公告；定向公告只有 A 可见
        JsonNode listA = getJson("/api/oms/announcements?account=" + fx.accountA(), tid);
        assertTrue(containsId(listA, allId));
        assertTrue(containsId(listA, specId));
        assertEquals(2, listA.size(), "草稿不可见，A 应恰见已发布的全员 + 定向两条");
        JsonNode listB = getJson("/api/oms/announcements?account=" + fx.accountB(), tid);
        assertTrue(containsId(listB, allId));
        assertTrue(!containsId(listB, specId), "指定客户外不可见");
        assertEquals(1, listB.size());

        // OMS 回读最小披露：无运营侧 createdBy 字段
        assertTrue(listA.get(0).path("createdBy").isMissingNode(), "OMS 面不出运营侧字段");

        // 子账号同见（客户内全账号同见、不做角色过滤）：A 的子账号见定向公告
        JsonNode listSub = getJson("/api/oms/announcements?account=" + fx.subAccountA(), tid);
        assertTrue(containsId(listSub, specId), "子账号与主账号同见定向公告");
        assertTrue(containsId(listSub, allId));

        // 废弃后不可见：废弃定向公告 → A 列表退出
        mockMvc.perform(post("/api/omp/announcements/" + specId + "/discard").header("X-Tenant-Id", tid))
                .andExpect(status().isOk());
        JsonNode listA2 = getJson("/api/oms/announcements?account=" + fx.accountA(), tid);
        assertTrue(!containsId(listA2, specId));
        assertEquals(1, listA2.size());
    }

    // ---------------------------------------------------------- ④ 弹窗确认

    @Test
    void announcement_popupAckFlow() throws Exception {
        Fx fx = scenario();
        long tid = fx.tenantId();
        long allId = createAndPublish(tid, "{\"title\":\"弹窗公告\",\"contentHtml\":\"<p>pop</p>\",\"audience\":\"ALL\",\"permanent\":true}");
        long specBId = createAndPublish(tid, "{\"title\":\"定向B公告\",\"contentHtml\":\"<p>b</p>\","
                + "\"audience\":\"SPECIFIC\",\"targetCustomerIds\":[" + fx.custB().getId() + "]}");

        // 待确认集：A 见全员公告；确认前在集内
        JsonNode pendingA = getJson("/api/oms/announcements/popup-pending?account=" + fx.accountA(), tid);
        assertTrue(containsId(pendingA, allId));
        assertTrue(!containsId(pendingA, specBId));

        // 确认回写：200 + confirmedAt 落值
        String ackResp = mockMvc.perform(post("/api/oms/announcements/" + allId + "/ack?account=" + fx.accountA())
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode ack = MAPPER.readTree(ackResp).path("data");
        assertEquals(allId, ack.path("announcementId").asLong());
        assertTrue(!ack.path("confirmedAt").isNull() && !ack.path("confirmedAt").asText().isBlank());
        String firstConfirmedAt = ack.path("confirmedAt").asText();

        // 确认后退出待确认集；公告区列表仍在（常驻靠列表，不靠弹窗）
        JsonNode pendingA2 = getJson("/api/oms/announcements/popup-pending?account=" + fx.accountA(), tid);
        assertTrue(!containsId(pendingA2, allId));
        JsonNode listA = getJson("/api/oms/announcements?account=" + fx.accountA(), tid);
        assertTrue(containsId(listA, allId));

        // 按账号维度：B 未确认 → 仍在 B 的待确认集（互不代偿）
        JsonNode pendingB = getJson("/api/oms/announcements/popup-pending?account=" + fx.accountB(), tid);
        assertTrue(containsId(pendingB, allId));
        assertTrue(containsId(pendingB, specBId));

        // 重复确认幂等：confirmedAt 不变
        String ackResp2 = mockMvc.perform(post("/api/oms/announcements/" + allId + "/ack?account=" + fx.accountA())
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        // 幂等口径：保留首次确认时刻（在内存值与 PG timestamp(6) 回读值之间有亚微秒
        // 舍入差，按毫秒精度比对同一时刻）
        assertEquals(java.time.Instant.parse(firstConfirmedAt).truncatedTo(java.time.temporal.ChronoUnit.MILLIS),
                java.time.Instant.parse(MAPPER.readTree(ackResp2).path("data").path("confirmedAt").asText())
                        .truncatedTo(java.time.temporal.ChronoUnit.MILLIS));

        // 不可见公告确认：404 不泄露存在性（A 确认定向 B 的公告）
        mockMvc.perform(post("/api/oms/announcements/" + specBId + "/ack?account=" + fx.accountA())
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("公告不存在: " + specBId));

        // 不存在公告确认：404；未知账号：ACCOUNT_NOT_FOUND
        mockMvc.perform(post("/api/oms/announcements/999999/ack?account=" + fx.accountA())
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/oms/announcements?account=ghost-ann").header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }
}
