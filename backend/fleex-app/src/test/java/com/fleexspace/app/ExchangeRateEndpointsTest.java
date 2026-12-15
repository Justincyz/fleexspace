package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 系统设置面补齐包（TC-WP01-014 汇率腿）：OMP 汇率管理 REST 面——
 * 汇率自维护（新增/原地更新 + updatedAt 上次更新时间留痕）、列表搜索、删除、
 * 操作日志（权限树「汇率管理」五节点：列表搜索/新增/编辑/删除/操作日志）。
 * 服务层 SystemSettingService.upsertRate/listRates 此前仅服务层、无 REST 面
 * （FEATURE-MAP 缺口④：014 未转维持）。品牌（D0011 关闭）与公告（P0010 待批）
 * 不在本面范围：本控制器不设品牌/公告任何映射。
 */
@AutoConfigureMockMvc
class ExchangeRateEndpointsTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    AuditLogRepository auditLogRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-FX-" + n, "汇率租户" + n, "5PAE").getId();
    }

    private void saveRate(long tid, String from, String to, String rate) throws Exception {
        mockMvc.perform(post("/api/omp/exchange-rates").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromCurrency\":\"" + from + "\",\"toCurrency\":\"" + to
                                + "\",\"rate\":" + rate + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fromCurrency").value(from))
                .andExpect(jsonPath("$.data.toCurrency").value(to))
                .andExpect(jsonPath("$.data.updatedAt").exists());
    }

    // ---------------------------------------------------------- 维护与回读

    @Test
    void createThenList_readBackConsistent_withUpdateTrace() throws Exception {
        long tid = newTenant();
        saveRate(tid, "USD", "EUR", "0.920000");
        saveRate(tid, "USD", "GBP", "0.790000");

        String body = mockMvc.perform(get("/api/omp/exchange-rates").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andReturn().getResponse().getContentAsString();
        // 金额类断言按仓库先例（FeeItemReadBackTest）：Jackson 解析后 BigDecimal 精确比对
        JsonNode eur = null;
        for (JsonNode node : new ObjectMapper().readTree(body).get("data")) {
            if ("EUR".equals(node.get("toCurrency").asText())) {
                eur = node;
            }
        }
        assertThat(eur).isNotNull();
        assertThat(new java.math.BigDecimal("0.92").compareTo(eur.get("rate").decimalValue())).isZero();
        assertThat(eur.get("createdAt").isNull()).isFalse();
        assertThat(eur.get("updatedAt").isNull()).isFalse();
    }

    @Test
    void saveSamePair_updatesInPlace_listStaysSingle_auditTwice() throws Exception {
        long tid = newTenant();
        saveRate(tid, "USD", "EUR", "0.920000");
        saveRate(tid, "USD", "EUR", "0.930000");

        String body = mockMvc.perform(get("/api/omp/exchange-rates").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andReturn().getResponse().getContentAsString();
        JsonNode only = new ObjectMapper().readTree(body).get("data").get(0);
        assertThat(new java.math.BigDecimal("0.93").compareTo(only.get("rate").decimalValue())).isZero();
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, "EXCHANGE_RATE_UPDATED"))
                .hasSize(2);
    }

    @Test
    void list_searchByKeyword_filtersPairs_otherTenantIsolated() throws Exception {
        long tid = newTenant();
        long other = newTenant();
        saveRate(tid, "USD", "EUR", "0.920000");
        saveRate(tid, "USD", "GBP", "0.790000");
        saveRate(tid, "EUR", "JPY", "170.500000");
        saveRate(other, "USD", "EUR", "0.910000");

        mockMvc.perform(get("/api/omp/exchange-rates").header("X-Tenant-Id", tid).param("keyword", "eur"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)));
        mockMvc.perform(get("/api/omp/exchange-rates").header("X-Tenant-Id", tid).param("keyword", "JPY"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].fromCurrency").value("EUR"));
        mockMvc.perform(get("/api/omp/exchange-rates").header("X-Tenant-Id", other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));
    }

    // ---------------------------------------------------------- 校验拒绝（原文）

    @Test
    void save_blankCurrency_rejected400Chinese() throws Exception {
        long tid = newTenant();
        mockMvc.perform(post("/api/omp/exchange-rates").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromCurrency\":\" \",\"toCurrency\":\"EUR\",\"rate\":0.92}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("币种不能为空")));
        mockMvc.perform(post("/api/omp/exchange-rates").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromCurrency\":\"USD\",\"toCurrency\":\"\",\"rate\":0.92}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("币种不能为空")));
    }

    @Test
    void save_nullOrNonPositiveRate_rejected400Chinese() throws Exception {
        long tid = newTenant();
        mockMvc.perform(post("/api/omp/exchange-rates").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromCurrency\":\"USD\",\"toCurrency\":\"EUR\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("汇率不能为空")));
        mockMvc.perform(post("/api/omp/exchange-rates").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromCurrency\":\"USD\",\"toCurrency\":\"EUR\",\"rate\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("汇率必须大于 0")));
        mockMvc.perform(post("/api/omp/exchange-rates").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromCurrency\":\"USD\",\"toCurrency\":\"EUR\",\"rate\":-1.5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("汇率必须大于 0")));
    }

    @Test
    void save_sameCurrencyPair_rejected400Chinese() throws Exception {
        long tid = newTenant();
        mockMvc.perform(post("/api/omp/exchange-rates").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromCurrency\":\"USD\",\"toCurrency\":\"USD\",\"rate\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("源币种与目标币种不能相同")));
    }

    // ---------------------------------------------------------- 删除

    @Test
    void delete_removesRate_audited_crossTenantAndMissing_404() throws Exception {
        long tid = newTenant();
        long other = newTenant();
        saveRate(tid, "USD", "EUR", "0.920000");
        String body = mockMvc.perform(get("/api/omp/exchange-rates").header("X-Tenant-Id", tid))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long id = ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.data[0].id")).longValue();

        // 他租户删不动（404 不泄露存在性）
        mockMvc.perform(delete("/api/omp/exchange-rates/" + id).header("X-Tenant-Id", other))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value(containsString("汇率不存在")));
        mockMvc.perform(get("/api/omp/exchange-rates").header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data", hasSize(1)));

        mockMvc.perform(delete("/api/omp/exchange-rates/" + id).header("X-Tenant-Id", tid))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/omp/exchange-rates").header("X-Tenant-Id", tid))
                .andExpect(jsonPath("$.data", hasSize(0)));
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, "EXCHANGE_RATE_DELETED"))
                .hasSize(1);

        mockMvc.perform(delete("/api/omp/exchange-rates/" + id).header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/omp/exchange-rates/999999999").header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound());
    }

    @Test
    void auditDetail_rateScaleUnified_updateAndDeleteSameForm() throws Exception {
        // 登记小项清理三（QA 第 38 轮登记③）：维护留痕请求原文与删除留痕落库 scale-8 形
        // 统一去尾零 plain 形，同一汇率两处 detail 逐字一致。
        long tid = newTenant();
        saveRate(tid, "USD", "JPY", "155.01000000");
        saveRate(tid, "USD", "JPY", "155.01");
        String body = mockMvc.perform(get("/api/omp/exchange-rates").header("X-Tenant-Id", tid))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long id = ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.data[0].id")).longValue();
        mockMvc.perform(delete("/api/omp/exchange-rates/" + id).header("X-Tenant-Id", tid))
                .andExpect(status().isOk());

        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, "EXCHANGE_RATE_UPDATED"))
                .extracting(com.fleexspace.platform.domain.AuditLog::getDetail)
                .containsExactly("USD->JPY=155.01", "USD->JPY=155.01");
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, "EXCHANGE_RATE_DELETED"))
                .extracting(com.fleexspace.platform.domain.AuditLog::getDetail)
                .containsExactly("USD->JPY=155.01");
    }

    // ---------------------------------------------------------- 操作日志

    @Test
    void operationLogs_scopedToExchangeRateActions() throws Exception {
        long tid = newTenant();
        saveRate(tid, "USD", "EUR", "0.920000");
        saveRate(tid, "USD", "EUR", "0.930000");

        mockMvc.perform(get("/api/omp/exchange-rates/operation-logs").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].targetType").value("ExchangeRate"))
                .andExpect(jsonPath("$.data.items[0].action").value("EXCHANGE_RATE_UPDATED"));
        // 分页非法拒绝不钳制（与审计日志面同口径）
        mockMvc.perform(get("/api/omp/exchange-rates/operation-logs").header("X-Tenant-Id", tid)
                        .param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("分页参数非法")));
    }
}
