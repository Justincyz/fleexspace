package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.ForecastPoolEntry;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.repo.ForecastPoolEntryRepository;
import com.fleexspace.integration.service.ForecastPoolService;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.PdaBindToken;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.PdaBindTokenRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖四十一轮：① 预报池 REJECTED 原地重评（§149 登记，订单池 §146 已做、
 * 预报池独缺——仓库配对缺失落池拒绝后配对修复重推此前被判重吞掉永久
 * 丢失；运营拒绝终态不复活）；② PDA bind-token 过期件清理面（§158 登记，
 * OMP 手动清理 dry-run 默认开、只删终态过期件、活跃令牌永不删）。
 * TDD 先红后绿。
 */
@AutoConfigureMockMvc
class DeepSweep41Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private final ObjectMapper json = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired ForecastPoolService forecastService;
    @Autowired ForecastPoolEntryRepository forecastRepository;
    @Autowired PdaBindTokenRepository bindTokenRepository;

    private ForecastPoolService.InboundForecastCommand cmd(String externalNo, String whCode) {
        return new ForecastPoolService.InboundForecastCommand(externalNo, "ID-" + externalNo,
                whCode, "TRK-" + externalNo, null, null,
                List.of(new OrderPoolService.PushLine("SKU-D41", 3, "Widget",
                        null, null, null, null, null)), null);
    }

    @Test
    void forecastIngestRejected_repushAfterPairingFixed_reevaluates() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D41-" + n, "深挖四十一租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D41WH" + n);
        w.setName("仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("预报客户" + n);
        c.setAdminAccount("d41cust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c = customerRepository.save(c);
        IntegrationConnection conn = connectionService.create(tid,
                new IntegrationConnectionService.CreateConnectionCommand(c.getId(),
                        "ERP-D41", IntegrationCanonical.Environment.PRODUCTION,
                        List.of(w.getId()), false, null, null), "op");
        connectionService.approve(tid, conn.getId(), "op");
        conn = connectionService.get(tid, conn.getId());

        var first = forecastService.pushInbound(conn, cmd("EXT-D41-1", "NO-SUCH-WH"), "body-1");
        assertEquals("REJECTED", first.outcome());

        var second = forecastService.pushInbound(conn, cmd("EXT-D41-1", w.getCode()), "body-1");
        assertNotEquals("DUPLICATE", second.outcome(), "摄入拒绝重推不得被判重吞掉");
        assertEquals(first.poolDocNo(), second.poolDocNo(), "原地重评保留 docNo");
        ForecastPoolEntry entry = forecastRepository
                .findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                        tid, conn.getId(), ForecastPoolEntry.ForecastType.INBOUND, "EXT-D41-1")
                .orElseThrow();
        assertNotEquals(ForecastPoolEntry.Status.REJECTED, entry.getStatus(),
                "重评后不得仍 REJECTED: " + entry.getHoldReason());
        assertEquals(w.getId(), entry.getWarehouseId());

        // 运营拒绝终态：重推仍 duplicate，不复活
        var third = forecastService.pushInbound(conn, cmd("EXT-D41-2", w.getCode()), "body-2");
        assertTrue(third.outcome().startsWith("ACCEPTED"), third.outcome());
        ForecastPoolEntry e2 = forecastRepository
                .findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                        tid, conn.getId(), ForecastPoolEntry.ForecastType.INBOUND, "EXT-D41-2")
                .orElseThrow();
        forecastService.reject(tid, e2.getId(), "运营判定不接", "op");
        var fourth = forecastService.pushInbound(conn, cmd("EXT-D41-2", w.getCode()), "body-2");
        assertEquals("DUPLICATE", fourth.outcome(), "运营拒绝为终态，重推不复活");
        assertEquals("REJECTED", fourth.status());
    }

    @Test
    void bindTokenCleanup_dryRunThenDelete_terminalOnly() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = 990_410_000L + n;
        Instant past = Instant.now().minusSeconds(3L * 24 * 3600);
        PdaBindToken expired = token(tid, "hash-exp-" + n, past, null, null);
        PdaBindToken revoked = token(tid, "hash-rev-" + n,
                Instant.now().plusSeconds(3600), null, past);
        PdaBindToken active = token(tid, "hash-act-" + n,
                Instant.now().plusSeconds(3600), null, null);

        JsonNode dry = cleanup(tid, "{\"dryRun\":true,\"retentionDays\":1}");
        assertEquals(2, dry.path("candidates").asLong(), dry.toString());
        assertEquals(0, dry.path("deleted").asLong());
        assertTrue(bindTokenRepository.findById(expired.getId()).isPresent());

        JsonNode real = cleanup(tid, "{\"dryRun\":false,\"retentionDays\":1}");
        assertEquals(2, real.path("deleted").asLong(), real.toString());
        assertTrue(bindTokenRepository.findById(expired.getId()).isEmpty());
        assertTrue(bindTokenRepository.findById(revoked.getId()).isEmpty());
        assertTrue(bindTokenRepository.findById(active.getId()).isPresent(), "活跃令牌永不删");
    }

    private PdaBindToken token(long tid, String hash, Instant expiresAt,
                               Instant consumedAt, Instant revokedAt) {
        PdaBindToken t = new PdaBindToken();
        t.setTenantId(tid);
        t.setWarehouseId(1L);
        t.setTokenHash(hash);
        t.setExpiresAt(expiresAt);
        t.setConsumedAt(consumedAt);
        t.setRevokedAt(revokedAt);
        t.setCreatedBy("op");
        t.setUpdatedBy("op");
        return bindTokenRepository.save(t);
    }

    private JsonNode cleanup(long tid, String body) throws Exception {
        String resp = mockMvc.perform(post("/api/omp/pda/bind-tokens/cleanup")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(resp).path("data");
    }
}
