package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.domain.RechargeVoucherAttachment;
import com.fleexspace.billing.repo.RechargeOrderRepository;
import com.fleexspace.billing.repo.RechargeVoucherAttachmentRepository;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖三十三轮（§152 接续登记）：消息 DTO 认领三字段下发、OMP 凭证
 * 保留期手动清理面（租户隔离 + dry-run 默认）。TDD 先红后绿。
 */
@AutoConfigureMockMvc
class DeepSweep33Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d33-op";
    private final ObjectMapper json = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired IntegrationMessageRepository messageRepository;
    @Autowired RechargeOrderRepository rechargeRepository;
    @Autowired RechargeVoucherAttachmentRepository voucherRepository;
    @Autowired JdbcTemplate jdbc;

    private long tenant() {
        return 990_330_000L + SEQ.incrementAndGet();
    }

    @Test
    void messageView_exposesClaimFields() throws Exception {
        long tid = tenant();
        IntegrationMessage m = new IntegrationMessage();
        m.setTenantId(tid);
        m.setDirection(IntegrationMessage.Direction.OUTBOUND);
        m.setConnectionId(7L);
        m.setMessageType("ORDER_CALLBACK");
        m.setDedupKey("d33-claim-1");
        m.setStatus(IntegrationMessage.Status.SENDING);
        m.setClaimedBy("dispatcher-1");
        Instant claimedAt = Instant.parse("2026-12-25T01:00:00Z");
        Instant leaseUntil = Instant.parse("2026-12-25T01:05:00Z");
        m.setClaimedAt(claimedAt);
        m.setLeaseUntil(leaseUntil);
        m.setCreatedBy(OP);
        m.setUpdatedBy(OP);
        messageRepository.save(m);

        String resp = mockMvc.perform(get("/api/omp/integration/messages")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode data = json.readTree(resp).path("data");
        assertEquals(1, data.size());
        JsonNode row = data.get(0);
        assertEquals("SENDING", row.path("status").asText());
        assertEquals("dispatcher-1", row.path("claimedBy").asText(),
                "认领人须下发前端呈现");
        assertTrue(row.path("claimedAt").asText().startsWith("2026-12-25T01:00"),
                "claimedAt 须下发: " + row);
        assertTrue(row.path("leaseUntil").asText().startsWith("2026-12-25T01:05"),
                "leaseUntil 须下发: " + row);
    }

    private RechargeVoucherAttachment oldVoucher(long tid, String docNo, String key) {
        RechargeOrder o = new RechargeOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(1L);
        o.setCurrency("USD");
        o.setAmount(new BigDecimal("100.0000"));
        o.setStatus(RechargeOrder.Status.APPROVED);
        o.setCreatedBy(OP);
        o.setUpdatedBy(OP);
        o = rechargeRepository.save(o);
        RechargeVoucherAttachment v = new RechargeVoucherAttachment();
        v.setTenantId(tid);
        v.setRechargeOrderId(o.getId());
        v.setCustomerId(1L);
        v.setFileName("voucher.pdf");
        v.setExtension("pdf");
        v.setSizeBytes(1234L);
        v.setStorageKey(key);
        v.setStatus(RechargeVoucherAttachment.Status.READY);
        v.setScanStatus(AnnouncementAttachment.ScanStatus.PASSED);
        v.setUploadedBy(OP);
        v.setCreatedBy(OP);
        v.setUpdatedBy(OP);
        v = voucherRepository.save(v);
        jdbc.update("update bl_recharge_voucher_attachment set created_at = ? where id = ?",
                Timestamp.from(Instant.now().minusSeconds(400L * 86400)), v.getId());
        return v;
    }

    private JsonNode cleanup(long tid, String body) throws Exception {
        String resp = mockMvc.perform(post("/api/omp/recharges/voucher-retention/cleanup")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return json.readTree(resp).path("data");
    }

    @Test
    void manualVoucherCleanup_tenantScoped_dryRunDefault_realRunRemovesOwnOnly()
            throws Exception {
        long tid = tenant();
        long other = tenant();
        RechargeVoucherAttachment own = oldVoucher(tid, "RC-D33-OWN",
                "d3300000000000000000000000000001");
        RechargeVoucherAttachment foreign = oldVoucher(other, "RC-D33-FOREIGN",
                "d3300000000000000000000000000002");

        // 省略 dryRun 默认只报不删；候选只计本租户
        JsonNode dry = cleanup(tid, "{\"retentionDays\":365}");
        assertTrue(dry.path("enabled").asBoolean());
        assertTrue(dry.path("dryRun").asBoolean(), "手动面默认 dry-run");
        assertEquals(1, dry.path("candidates").asLong(), "候选租户隔离");
        assertEquals(0, dry.path("removed").asLong());
        assertEquals(RechargeVoucherAttachment.Status.READY,
                voucherRepository.findById(own.getId()).orElseThrow().getStatus());

        JsonNode real = cleanup(tid, "{\"retentionDays\":365,\"dryRun\":false}");
        assertEquals(1, real.path("removed").asLong());
        RechargeVoucherAttachment removed =
                voucherRepository.findById(own.getId()).orElseThrow();
        assertEquals(RechargeVoucherAttachment.Status.REMOVED, removed.getStatus());
        assertFalse(removed.isDownloadable());
        assertEquals(RechargeVoucherAttachment.Status.READY,
                voucherRepository.findById(foreign.getId()).orElseThrow().getStatus(),
                "他租户凭证不得被手动清理连坐");
    }

    @Test
    void manualVoucherCleanup_invalidRetentionDays_rejected() throws Exception {
        long tid = tenant();
        mockMvc.perform(post("/api/omp/recharges/voucher-retention/cleanup")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"retentionDays\":0,\"dryRun\":false}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/omp/recharges/voucher-retention/cleanup")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"retentionDays\":-5,\"dryRun\":false}"))
                .andExpect(status().isBadRequest());
    }
}
