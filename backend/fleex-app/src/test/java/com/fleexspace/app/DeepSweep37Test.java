package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.service.WarningTimeoutScanService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.WorkTicket;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.WorkTicketRepository;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.WarningMessageService;
import com.fleexspace.platform.service.WarningRuleService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖三十七轮（§156 接续登记销项）：工单附件（复用公告附件存储/文件头/
 * 扫描/容量口径，三端定界）+ 满意度评价（解决后客户一次评价）+ 工单 SLA
 * 超时预警条件（阈值型，扫描接入预警超时扫描、去重同现行口径）。TDD 先红后绿。
 */
@AutoConfigureMockMvc
class DeepSweep37Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d37-op";
    private final ObjectMapper json = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired CustomerRepository customerRepository;
    @Autowired WorkTicketRepository ticketRepository;
    @Autowired OmsAccountService omsAccountService;
    @Autowired WarningRuleService ruleService;
    @Autowired WarningMessageService messageService;
    @Autowired WarningTimeoutScanService scanService;
    @PersistenceContext EntityManager em;
    @Autowired PlatformTransactionManager txManager;

    private long tenant() {
        return 990_370_000L + SEQ.incrementAndGet();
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

    private Customer customer(long tid, String code) {
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode(code);
        c.setName(code + "客户");
        c.setAdminAccount(code.toLowerCase() + "-admin");
        c.setStatus(Customer.Status.ACTIVE);
        c.setCreatedBy(OP);
        c.setUpdatedBy(OP);
        return customerRepository.save(c);
    }

    private long createTicket(long tid, String account, Long warehouseId) throws Exception {
        JsonNode created = call(post("/api/oms/tickets").param("account", account)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"附件评价工单\",\"warehouseId\":" + warehouseId + "}"), tid);
        return created.path("data").path("id").asLong();
    }

    @Test
    void ticketAttachments_threeEndsScopedAndTerminalBlocked() throws Exception {
        long tid = tenant();
        Warehouse wh = warehouse(tid, "D37WH01");
        Warehouse otherWh = warehouse(tid, "D37WH02");
        Customer cust = customer(tid, "D37CUST1");
        Customer other = customer(tid, "D37CUST2");
        omsAccountService.createAdminAccount(tid, cust.getId(), "d37cust", "D37!23456789", null, null);
        omsAccountService.createAdminAccount(tid, other.getId(), "d37other", "D37!23456789", null, null);
        long ticketId = createTicket(tid, "d37cust", wh.getId());

        byte[] pdf = "%PDF-1.4 d37 evidence".getBytes(StandardCharsets.UTF_8);
        JsonNode up = call(multipart("/api/oms/tickets/" + ticketId + "/attachments")
                .file(new MockMultipartFile("file", "evidence.pdf", "application/pdf", pdf))
                .param("account", "d37cust"), tid);
        JsonNode att = up.path("data");
        long attId = att.path("id").asLong();
        assertEquals("READY", att.path("status").asText(), att.toString());
        assertTrue(att.path("downloadable").asBoolean());
        assertFalse(att.has("storageKey"), "storage_key 永不回前端");

        // 他客户清单/下载 404 不泄露
        assertEquals("NOT_FOUND", callErr(get("/api/oms/tickets/" + ticketId + "/attachments")
                .param("account", "d37other"), tid).path("code").asText());
        // OMP 清单 + 下载字节一致
        JsonNode ompList = call(get("/api/omp/tickets/" + ticketId + "/attachments"), tid);
        assertEquals(1, ompList.path("data").size());
        byte[] body = mockMvc.perform(get("/api/omp/tickets/" + ticketId
                        + "/attachments/" + attId + "/download").header("X-Tenant-Id", tid))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertEquals(new String(pdf, StandardCharsets.UTF_8),
                new String(body, StandardCharsets.UTF_8));
        // WMS 本仓可传、他仓 404
        JsonNode wmsUp = call(multipart("/api/wms/tickets/" + ticketId + "/attachments")
                .file(new MockMultipartFile("file", "wh.pdf", "application/pdf", pdf))
                .param("warehouseId", String.valueOf(wh.getId())), tid);
        assertEquals("READY", wmsUp.path("data").path("status").asText());
        assertEquals("NOT_FOUND", callErr(get("/api/wms/tickets/" + ticketId + "/attachments")
                .param("warehouseId", String.valueOf(otherWh.getId())), tid).path("code").asText());

        // 终态不可再传附件（运营取消后）
        call(post("/api/omp/tickets/" + ticketId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\"}"), tid);
        JsonNode blocked = callErr(multipart("/api/oms/tickets/" + ticketId + "/attachments")
                .file(new MockMultipartFile("file", "late.pdf", "application/pdf", pdf))
                .param("account", "d37cust"), tid);
        assertTrue(!"0".equals(blocked.path("code").asText()), blocked.toString());
    }

    @Test
    void ticketRating_afterResolvedOnceOnly() throws Exception {
        long tid = tenant();
        Customer cust = customer(tid, "D37CUST3");
        Customer other = customer(tid, "D37CUST4");
        omsAccountService.createAdminAccount(tid, cust.getId(), "d37rater", "D37!23456789", null, null);
        omsAccountService.createAdminAccount(tid, other.getId(), "d37stranger", "D37!23456789", null, null);
        long ticketId = createTicket(tid, "d37rater", null);

        // 未解决不可评价
        JsonNode early = callErr(post("/api/oms/tickets/" + ticketId + "/rating")
                .param("account", "d37rater").contentType(MediaType.APPLICATION_JSON)
                .content("{\"score\":5,\"comment\":\"太早\"}"), tid);
        assertTrue(!"0".equals(early.path("code").asText()), early.toString());

        call(post("/api/omp/tickets/" + ticketId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"IN_PROGRESS\"}"), tid);
        call(post("/api/omp/tickets/" + ticketId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"RESOLVED\",\"resolution\":\"已处理\"}"), tid);

        // 他人评价 404；分数越界拒绝
        assertEquals("NOT_FOUND", callErr(post("/api/oms/tickets/" + ticketId + "/rating")
                .param("account", "d37stranger").contentType(MediaType.APPLICATION_JSON)
                .content("{\"score\":5}"), tid).path("code").asText());
        JsonNode badScore = callErr(post("/api/oms/tickets/" + ticketId + "/rating")
                .param("account", "d37rater").contentType(MediaType.APPLICATION_JSON)
                .content("{\"score\":6}"), tid);
        assertTrue(!"0".equals(badScore.path("code").asText()), badScore.toString());

        JsonNode rated = call(post("/api/oms/tickets/" + ticketId + "/rating")
                .param("account", "d37rater").contentType(MediaType.APPLICATION_JSON)
                .content("{\"score\":4,\"comment\":\"处理及时\"}"), tid);
        assertEquals(4, rated.path("data").path("satisfactionScore").asInt());
        assertEquals("处理及时", rated.path("data").path("satisfactionComment").asText());
        assertFalse(rated.path("data").path("ratedAt").isNull());

        // 一次评价定版，重复评价拒绝
        JsonNode again = callErr(post("/api/oms/tickets/" + ticketId + "/rating")
                .param("account", "d37rater").contentType(MediaType.APPLICATION_JSON)
                .content("{\"score\":1}"), tid);
        assertTrue(!"0".equals(again.path("code").asText()), again.toString());
    }

    @Test
    void ticketSlaTimeout_scanCreatesDedupedWarning() {
        long tid = tenant();
        Customer cust = customer(tid, "D37CUST5");
        WarningCondition sla = WarningCondition.valueOf("WORK_TICKET_SLA_TIMEOUT");
        assertTrue(sla.isThresholdRequired());
        ruleService.create(tid, new WarningRuleService.SaveCommand("工单SLA规则",
                WarningRule.RemindType.SYSTEM_NOTICE, null,
                List.of(new WarningConditionSpec(sla, 24)), true), OP);

        WorkTicket stale = new WorkTicket();
        stale.setTenantId(tid);
        stale.setDocNo("WO-D37-STALE");
        stale.setCustomerId(cust.getId());
        stale.setStatus(WorkTicket.Status.IN_PROGRESS);
        stale.setTitle("超时工单");
        stale.setCreatedBy(OP);
        stale.setUpdatedBy(OP);
        stale = ticketRepository.save(stale);
        WorkTicket waiting = new WorkTicket();
        waiting.setTenantId(tid);
        waiting.setDocNo("WO-D37-WAIT");
        waiting.setCustomerId(cust.getId());
        waiting.setStatus(WorkTicket.Status.WAITING_CUSTOMER);
        waiting.setTitle("等客户工单");
        waiting.setCreatedBy(OP);
        waiting.setUpdatedBy(OP);
        waiting = ticketRepository.save(waiting);
        Instant back = Instant.now().minus(72, ChronoUnit.HOURS);
        long staleId = stale.getId();
        long waitingId = waiting.getId();
        new TransactionTemplate(txManager).executeWithoutResult(s -> {
            em.createQuery("update WorkTicket t set t.updatedAt = :w where t.id in (:a, :b)")
                    .setParameter("w", back).setParameter("a", staleId)
                    .setParameter("b", waitingId).executeUpdate();
            em.flush();
            em.clear();
        });

        int created = scanService.scanTenant(tid, Instant.now());
        assertEquals(1, created, "仅处理中超时工单命中，等客户不计 SLA");
        assertEquals(0, scanService.scanTenant(tid, Instant.now()), "去重：重复扫描不重复生成");
        assertTrue(messageService.list(tid, new WarningMessageService.MessageFilter(
                "WORK_TICKET_SLA_TIMEOUT", null, null, null, null, null, null, null, null))
                .stream().anyMatch(m -> "WO-D37-STALE".equals(m.getDocNo())));
    }
}
