package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖二十轮·契约缺口两面（frontend §114 登记）：
 * ① OMP 客户编辑此前无更新端点（real 行按钮禁用）——POST /api/omp/customers/{id}
 *    资料更新：null 维不改、空串清除可空维、名称空白拒绝、可用仓库须为本租户
 *    真实仓库、软删客户拒绝编辑、审计 CUSTOMER_UPDATED 只落字段名不落联系方式原文；
 *    代码/管理员账号/状态/余额/财务字段不在本面（各有专用端点或不可改）。
 * ② OMS 发起截单此前无端点（仅 WMS 面，real 禁用）——POST
 *    /api/oms/outbound-orders/{id}/request-interception：account 归属定界，
 *    他客户 id 404 不泄露存在性（§122 同口径），本客户仓库处理中订单落
 *    WMS 截单队列（REQUESTED），重复发起明示拒绝。
 */
@AutoConfigureMockMvc
class DeepSweep20ContractGapsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String ADMIN_PW = "Init#9kQ2xYz";

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired OutboundOrderRepository outboundOrderRepository;
    @Autowired AuditLogRepository auditLogRepository;

    private Customer createCustomer(long tid, String adminAccount) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "原名-" + adminAccount, "Old Co.", "US", adminAccount, ADMIN_PW,
                adminAccount + "@example.com", "13800003333", false, Set.of(),
                "old@example.com", "13800001111"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        return c;
    }

    private Warehouse warehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName("仓" + code);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        return warehouseRepository.save(w);
    }

    @Test
    void ompCustomerUpdate_nullKeeps_blankClears_warehouseValidated_audited() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D20C-" + n, "深挖二十客户租户" + n, "5PAE").getId();
        Customer c = createCustomer(tid, "d20-admin-" + n);
        Warehouse w = warehouse(tid, "D20WH" + n);

        // 部分更新：改名 + 公司清空（空串）+ 国家 null 不改 + 免审开 + 可用仓库 + 联系方式
        mockMvc.perform(post("/api/omp/customers/" + c.getId())
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"新名\",\"company\":\"\",\"country\":null,"
                                + "\"productReviewExempt\":true,\"usableWarehouseIds\":[" + w.getId() + "],"
                                + "\"contactEmail\":\"new@example.com\",\"contactPhone\":\"13900002222\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("新名"))
                .andExpect(jsonPath("$.data.company").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.country").value("US"))
                .andExpect(jsonPath("$.data.productReviewExempt").value(true))
                .andExpect(jsonPath("$.data.contactEmail").value("new@example.com"))
                .andExpect(jsonPath("$.data.code").value(c.getCode()))
                .andExpect(jsonPath("$.data.adminAccount").value(c.getAdminAccount()))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        Customer saved = customerService.getCustomer(tid, c.getId());
        assertThat(saved.getUsableWarehouseIds()).containsExactly(w.getId());

        // 审计：CUSTOMER_UPDATED 存在且 detail 只落字段名、不落联系方式原文
        var logs = auditLogRepository.findAll().stream()
                .filter(l -> l.getTenantId() != null && l.getTenantId() == tid
                        && "CUSTOMER_UPDATED".equals(l.getAction()))
                .toList();
        assertThat(logs).hasSize(1);
        assertThat(logs.get(0).getDetail()).contains("name").doesNotContain("new@example.com")
                .doesNotContain("13900002222");

        // 名称空白拒绝、原值不变
        mockMvc.perform(post("/api/omp/customers/" + c.getId())
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(customerService.getCustomer(tid, c.getId()).getName()).isEqualTo("新名");

        // 可用仓库含不存在 id：明示拒绝、不落悬空引用
        mockMvc.perform(post("/api/omp/customers/" + c.getId())
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"usableWarehouseIds\":[999999]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(customerService.getCustomer(tid, c.getId()).getUsableWarehouseIds())
                .containsExactly(w.getId());

        // 他租户客户 id：404
        long tid2 = tenantService.createTenant("T-D20C2-" + n, "深挖二十他租户" + n, "5PAE").getId();
        mockMvc.perform(post("/api/omp/customers/" + c.getId())
                        .header("X-Tenant-Id", tid2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"串租户\"}"))
                .andExpect(status().isNotFound());

        // 软删客户拒绝编辑
        customerService.softDeleteCustomer(tid, c.getId(), "op");
        mockMvc.perform(post("/api/omp/customers/" + c.getId())
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"删后改\"}"))
                .andExpect(status().isConflict());
        assertThat(customerService.getCustomer(tid, c.getId()).getName()).isEqualTo("新名");
    }

    @Test
    void omsRequestInterception_ownOrderQueued_otherCustomer404_repeatRejected() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D20I-" + n, "深挖二十截单租户" + n, "5PAE").getId();
        String adminA = "d20i-admin-a-" + n;
        Customer a = createCustomer(tid, adminA);
        Customer b = createCustomer(tid, "d20i-admin-b-" + n);

        OutboundOrder own = new OutboundOrder();
        own.setTenantId(tid);
        own.setDocNo("D20-OB-A-" + n);
        own.setCustomerId(a.getId());
        own.setWarehouseId(1L);
        own.setChannelCode("CH-D20");
        own.setOmsStatus(OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING);
        own.setWmsStatus(OutboundOrder.WmsStatus.PENDING);
        own = outboundOrderRepository.save(own);

        OutboundOrder other = new OutboundOrder();
        other.setTenantId(tid);
        other.setDocNo("D20-OB-B-" + n);
        other.setCustomerId(b.getId());
        other.setWarehouseId(1L);
        other.setChannelCode("CH-D20");
        other.setOmsStatus(OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING);
        other.setWmsStatus(OutboundOrder.WmsStatus.PENDING);
        other = outboundOrderRepository.save(other);

        // 他客户单：404 不泄露存在性，订单截单状态不动
        mockMvc.perform(post("/api/oms/outbound-orders/" + other.getId() + "/request-interception")
                        .header("X-Tenant-Id", tid)
                        .param("account", adminA).param("reason", "客户改址"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        assertThat(outboundOrderRepository.findById(other.getId()).orElseThrow()
                .getInterceptionStatus()).isEqualTo(OutboundOrder.InterceptionStatus.NONE);

        // 本客户单：落截单申请 REQUESTED + 订单状态位 REQUESTED
        mockMvc.perform(post("/api/oms/outbound-orders/" + own.getId() + "/request-interception")
                        .header("X-Tenant-Id", tid)
                        .param("account", adminA).param("reason", "客户改址"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REQUESTED"))
                .andExpect(jsonPath("$.data.outboundOrderId").value(own.getId().intValue()))
                .andExpect(jsonPath("$.data.reason").value("客户改址"));
        assertThat(outboundOrderRepository.findById(own.getId()).orElseThrow()
                .getInterceptionStatus()).isEqualTo(OutboundOrder.InterceptionStatus.REQUESTED);

        // 重复发起：明示拒绝（ILLEGAL_STATE_TRANSITION → 409）
        mockMvc.perform(post("/api/oms/outbound-orders/" + own.getId() + "/request-interception")
                        .header("X-Tenant-Id", tid)
                        .param("account", adminA).param("reason", "再截一次"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"));
    }
}
