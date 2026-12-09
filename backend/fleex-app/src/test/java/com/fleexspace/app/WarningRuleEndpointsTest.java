package com.fleexspace.app;

import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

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
 * 预警规则 REST 面（P0009 / 契约 OMP v1.0.16）：CRUD + 启停 + 校验明示 +
 * webhook 地址密钥口径（视图只出掩码 + 长度、明文永不出现在响应中）+ 测试推送双渠道。
 * webhook 传输以桩替换（WarningWebhookStub），errcode 判定走真实解析逻辑。
 */
@AutoConfigureMockMvc
@Import(WarningWebhookStub.Config.class)
class WarningRuleEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String WEBHOOK = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=SECRETKEY-1234567890";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarningWebhookStub.StubTransport stub;

    @BeforeEach
    void resetStub() {
        stub.reset();
    }

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-WR-" + n, "预警规则租户" + n, "5PAE").getId();
    }

    private String noticeRuleJson(String name) {
        return "{\"name\":\"" + name + "\",\"remindType\":\"SYSTEM_NOTICE\",\"conditions\":"
                + "[{\"code\":\"INBOUND_DISCREPANCY\",\"thresholdHours\":null},"
                + "{\"code\":\"INBOUND_PUTAWAY_TIMEOUT\",\"thresholdHours\":24}]}";
    }

    private String webhookRuleJson(String name) {
        return "{\"name\":\"" + name + "\",\"remindType\":\"WECOM_WEBHOOK\",\"remindTarget\":\"" + WEBHOOK
                + "\",\"conditions\":[{\"code\":\"ORDER_EXCEPTION_DROPSHIP\",\"thresholdHours\":null}]}";
    }

    private long createRule(long tid, String json) throws Exception {
        String resp = mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(resp)
                .path("data").path("id").asLong();
    }

    // ---------------------------------------------------------- 建/读/掩码

    @Test
    void createNoticeRule_viewHasNoTarget() throws Exception {
        long tid = newTenant();
        mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(noticeRuleJson("系统提示规则")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("系统提示规则"))
                .andExpect(jsonPath("$.data.remindType").value("SYSTEM_NOTICE"))
                .andExpect(jsonPath("$.data.remindTargetPresent").value(false))
                .andExpect(jsonPath("$.data.conditions", hasSize(2)))
                .andExpect(jsonPath("$.data.conditions[1].thresholdHours").value(24))
                .andExpect(jsonPath("$.data.enabled").value(true));
    }

    @Test
    void createWebhookRule_viewMasksTargetAndNeverLeaksPlaintext() throws Exception {
        long tid = newTenant();
        mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(webhookRuleJson("群推送规则")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remindTargetPresent").value(true))
                .andExpect(jsonPath("$.data.remindTargetMasked").value("********"))
                .andExpect(jsonPath("$.data.remindTargetLength").value(WEBHOOK.length()))
                .andExpect(content().string(not(containsString("SECRETKEY"))));
        // 列表面同样不漏明文
        mockMvc.perform(get("/api/omp/warning-rules").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(content().string(not(containsString("SECRETKEY"))));
    }

    // ---------------------------------------------------------- 校验明示

    @Test
    void create_validationFailuresAreExplicit() throws Exception {
        long tid = newTenant();
        // 条件集为空
        mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"remindType\":\"SYSTEM_NOTICE\",\"conditions\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("推送条件不能为空")));
        // 阈值型缺阈值
        mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"remindType\":\"SYSTEM_NOTICE\",\"conditions\":"
                                + "[{\"code\":\"INBOUND_PUTAWAY_TIMEOUT\",\"thresholdHours\":null}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("超时小时阈值")));
        // 事件型带阈值
        mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"remindType\":\"SYSTEM_NOTICE\",\"conditions\":"
                                + "[{\"code\":\"INBOUND_DAMAGE\",\"thresholdHours\":3}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("不得填写超时阈值")));
        // 条件重复
        mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"remindType\":\"SYSTEM_NOTICE\",\"conditions\":"
                                + "[{\"code\":\"INBOUND_DAMAGE\"},{\"code\":\"INBOUND_DAMAGE\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("推送条件重复")));
        // WEBHOOK 缺地址
        mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"remindType\":\"WECOM_WEBHOOK\",\"conditions\":"
                                + "[{\"code\":\"INBOUND_DAMAGE\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("webhook 地址")));
    }

    @Test
    void create_blankName_chineseValidationMessage() throws Exception {
        long tid = newTenant();
        // 名称为空白：回中文文案（与服务层「规则名称不能为空」同源），不得回 Bean Validation 英文原文（O-30-02）
        mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"  \",\"remindType\":\"SYSTEM_NOTICE\",\"conditions\":"
                                + "[{\"code\":\"INBOUND_DAMAGE\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("规则名称不能为空")))
                .andExpect(jsonPath("$.message").value(not(containsString("must not be blank"))));
        // 名称缺失（null）同口径
        mockMvc.perform(post("/api/omp/warning-rules").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remindType\":\"SYSTEM_NOTICE\",\"conditions\":"
                                + "[{\"code\":\"INBOUND_DAMAGE\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("规则名称不能为空")));
    }

    // ---------------------------------------------------------- 更新/启停/删除/隔离

    @Test
    void update_keepsTargetWhenOmitted_clearsToNotice_switchBackRequiresTarget() throws Exception {
        long tid = newTenant();
        long id = createRule(tid, webhookRuleJson("保留地址规则"));
        // 更新不带 remindTarget → 保留（长度不变）
        mockMvc.perform(put("/api/omp/warning-rules/" + id).header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"改名规则\",\"remindType\":\"WECOM_WEBHOOK\",\"conditions\":"
                                + "[{\"code\":\"INBOUND_DAMAGE\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("改名规则"))
                .andExpect(jsonPath("$.data.remindTargetLength").value(WEBHOOK.length()));
        // 切 SYSTEM_NOTICE → 对象自动清空
        mockMvc.perform(put("/api/omp/warning-rules/" + id).header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"改名规则\",\"remindType\":\"SYSTEM_NOTICE\",\"conditions\":"
                                + "[{\"code\":\"INBOUND_DAMAGE\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remindTargetPresent").value(false));
        // 再切回 WEBHOOK 不带地址 → 400 明示
        mockMvc.perform(put("/api/omp/warning-rules/" + id).header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"改名规则\",\"remindType\":\"WECOM_WEBHOOK\",\"conditions\":"
                                + "[{\"code\":\"INBOUND_DAMAGE\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("webhook 地址")));
    }

    @Test
    void setEnabledAndDeleteAndTenantIsolation() throws Exception {
        long tid = newTenant();
        long other = newTenant();
        long id = createRule(tid, noticeRuleJson("启停规则"));
        mockMvc.perform(post("/api/omp/warning-rules/" + id + "/enabled").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));
        // 他租户不可见、不可删
        mockMvc.perform(get("/api/omp/warning-rules/" + id).header("X-Tenant-Id", other))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/omp/warning-rules").header("X-Tenant-Id", other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
        // 删除后详情 404
        mockMvc.perform(delete("/api/omp/warning-rules/" + id).header("X-Tenant-Id", tid))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/omp/warning-rules/" + id).header("X-Tenant-Id", tid))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------- 测试推送

    @Test
    void testPush_noticeCreatesTestMessageInQueue() throws Exception {
        long tid = newTenant();
        long id = createRule(tid, noticeRuleJson("测试入队规则"));
        mockMvc.perform(post("/api/omp/warning-rules/" + id + "/test-push").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.warningMessageId").isNumber());
        mockMvc.perform(get("/api/omp/warning-messages").header("X-Tenant-Id", tid)
                        .param("warningType", "TEST"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].docType").value("TEST"))
                .andExpect(jsonPath("$.data[0].pushStatus").value("NOT_REQUIRED"));
    }

    @Test
    void testPush_webhookErrcodeDecides() throws Exception {
        long tid = newTenant();
        long id = createRule(tid, webhookRuleJson("测试推送规则"));
        // errcode=0 → 成功；桩收到 markdown 体且不含明文回显问题（请求体本就发往该地址，仅断言形态）
        stub.responseBody = "{\"errcode\":0,\"errmsg\":\"ok\"}";
        mockMvc.perform(post("/api/omp/warning-rules/" + id + "/test-push").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.errcode").value(0));
        org.junit.jupiter.api.Assertions.assertEquals(1, stub.calls.get());
        org.junit.jupiter.api.Assertions.assertTrue(stub.bodies.get(0).contains("\"msgtype\":\"markdown\""));
        // errcode=93000（key 失效）→ 失败且原文回传
        stub.responseBody = "{\"errcode\":93000,\"errmsg\":\"invalid webhook url\"}";
        mockMvc.perform(post("/api/omp/warning-rules/" + id + "/test-push").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(false))
                .andExpect(jsonPath("$.data.errcode").value(93000))
                .andExpect(jsonPath("$.data.message").value(containsString("invalid webhook url")));
    }
}
