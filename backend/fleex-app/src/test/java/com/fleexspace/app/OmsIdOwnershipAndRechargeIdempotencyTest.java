package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.repo.BillRepository;
import com.fleexspace.billing.repo.RechargeOrderRepository;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖三轮·后端：OMS id 型端点归属 + 充值幂等键。
 * §121 已堵 customerId 自报；本轮逐面核 path id——入库提交/取消/状态、
 * 出库提交/确认截断/取消/改邮编/改渠道、账单确认此前只按租户取单，
 * 客户 A 令牌可操作客户 B 单据。口径：account 归属客户定界，他客户
 * id 一律 404 不泄露存在性。充值重复提交以 Idempotency-Key 去重。
 */
@AutoConfigureMockMvc
class OmsIdOwnershipAndRechargeIdempotencyTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ADMIN_PW = "Init#9kQ2xYz";

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired OutboundOrderRepository outboundOrderRepository;
    @Autowired BillRepository billRepository;
    @Autowired RechargeOrderRepository rechargeOrderRepository;

    private Customer createCustomer(long tid, String adminAccount) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "归属客户-" + adminAccount, "Owner Co.", "US", adminAccount, ADMIN_PW,
                adminAccount + "@example.com", "13800003333", true, Set.of(),
                adminAccount + "@example.com", "13800003333"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        return c;
    }

    private String ssoBearer(long tid, long customerId) throws Exception {
        ResultActions ra = mockMvc.perform(post("/api/omp/customers/" + customerId + "/sso-login")
                .header("X-Tenant-Id", tid));
        ra.andExpect(status().isOk());
        JsonNode data = MAPPER.readTree(ra.andReturn().getResponse().getContentAsString()).path("data");
        return data.path("bearerToken").asText();
    }

    private InboundOrder inbound(long tid, long customerId, String docNo) {
        InboundOrder o = new InboundOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(customerId);
        o.setWarehouseId(1L);
        o.setArrivalType(InboundOrder.ArrivalType.CARTON);
        o.setStatus(InboundOrder.Status.DRAFT);
        return inboundOrderRepository.save(o);
    }

    private OutboundOrder outbound(long tid, long customerId, String docNo,
                                   OutboundOrder.OmsStatus omsStatus) {
        OutboundOrder o = new OutboundOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(customerId);
        o.setWarehouseId(1L);
        o.setChannelCode("CH-OWN");
        o.setOmsStatus(omsStatus);
        o.setTruncationNotice("超量截断待确认");
        return outboundOrderRepository.save(o);
    }

    private Bill bill(long tid, long customerId, String docNo) {
        Bill b = new Bill();
        b.setTenantId(tid);
        b.setDocNo(docNo);
        b.setCustomerId(customerId);
        b.setCurrency("USD");
        b.setPeriodStart(LocalDate.of(2026, 12, 1));
        b.setPeriodEnd(LocalDate.of(2026, 12, 31));
        b.setTotalAmount(new BigDecimal("10.0000"));
        b.setStatus(Bill.Status.RECONCILING);
        return billRepository.save(b);
    }

    @Test
    void omsToken_cannotOperateOtherCustomerDocumentsById() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-OWN-" + n, "归属租户" + n, "5PAE").getId();
        String adminA = "own-admin-a-" + n;
        Customer a = createCustomer(tid, adminA);
        Customer b = createCustomer(tid, "own-admin-b-" + n);
        String bearerA = ssoBearer(tid, a.getId());

        InboundOrder bInbound = inbound(tid, b.getId(), "OWN-IB-B-" + n);
        OutboundOrder bOutbound = outbound(tid, b.getId(), "OWN-OB-B-" + n,
                OutboundOrder.OmsStatus.ABNORMAL);
        OutboundOrder bDraft = outbound(tid, b.getId(), "OWN-OBD-B-" + n,
                OutboundOrder.OmsStatus.DRAFT);
        Bill bBill = bill(tid, b.getId(), "OWN-BILL-B-" + n);

        // 入库：提交/取消/状态
        mockMvc.perform(post("/api/oms/inbound-orders/" + bInbound.getId() + "/submit")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(post("/api/oms/inbound-orders/" + bInbound.getId() + "/cancel")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/oms/inbound-orders/" + bInbound.getId() + "/status")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA))
                .andExpect(status().isNotFound());
        assertEquals(InboundOrder.Status.DRAFT,
                inboundOrderRepository.findById(bInbound.getId()).orElseThrow().getStatus());

        // 出库：提交/确认截断/取消/改邮编/改渠道
        mockMvc.perform(post("/api/oms/outbound-orders/" + bDraft.getId() + "/submit")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/oms/outbound-orders/" + bOutbound.getId() + "/confirm-truncation")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/oms/outbound-orders/" + bDraft.getId() + "/cancel")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/oms/outbound-orders/" + bOutbound.getId() + "/change-zip")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA)
                        .param("newZip", "90210"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/oms/outbound-orders/" + bOutbound.getId() + "/change-channel")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA)
                        .param("channelCode", "CH-X").param("channelType", "WAREHOUSE_LABEL"))
                .andExpect(status().isNotFound());
        assertEquals(OutboundOrder.OmsStatus.DRAFT,
                outboundOrderRepository.findById(bDraft.getId()).orElseThrow().getOmsStatus());

        // 账单确认（不可逆动作更须定界）
        mockMvc.perform(post("/api/oms/billing/bills/" + bBill.getId() + "/confirm")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA))
                .andExpect(status().isNotFound());
        assertEquals(Bill.Status.RECONCILING,
                billRepository.findById(bBill.getId()).orElseThrow().getStatus());

        // 本客户单据不受影响：状态可读、提交可达
        InboundOrder aInbound = inbound(tid, a.getId(), "OWN-IB-A-" + n);
        mockMvc.perform(get("/api/oms/inbound-orders/" + aInbound.getId() + "/status")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/oms/inbound-orders/" + aInbound.getId() + "/submit")
                        .header("Authorization", "Bearer " + bearerA).param("account", adminA))
                .andExpect(status().isOk());
    }

    @Test
    void recharge_sameIdempotencyKey_replaysOriginal_differentPayloadConflicts() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-IDEM-" + n, "幂等租户" + n, "5PAE").getId();
        String adminA = "idem-admin-a-" + n;
        Customer a = createCustomer(tid, adminA);
        String bearerA = ssoBearer(tid, a.getId());
        String key = "recharge-key-" + n;
        String body = "{\"currency\":\"USD\",\"amount\":25.5,\"serialNo\":\"BANK-" + n
                + "\",\"voucherRef\":\"V-" + n + "\"}";

        ResultActions first = mockMvc.perform(post("/api/oms/billing/recharges")
                        .header("Authorization", "Bearer " + bearerA)
                        .header("Idempotency-Key", key)
                        .param("customerId", String.valueOf(a.getId()))
                        .param("account", adminA)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        long firstId = MAPPER.readTree(first.andReturn().getResponse().getContentAsString())
                .path("data").path("id").asLong();

        // 同键同载荷重复提交（双击/重试）：回原单，不重复落单
        mockMvc.perform(post("/api/oms/billing/recharges")
                        .header("Authorization", "Bearer " + bearerA)
                        .header("Idempotency-Key", key)
                        .param("customerId", String.valueOf(a.getId()))
                        .param("account", adminA)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(firstId));
        assertEquals(1, rechargeOrderRepository
                .findByTenantIdAndCustomerIdOrderByIdAsc(tid, a.getId()).size());

        // 同键异载荷：409 明示，不静默改单
        mockMvc.perform(post("/api/oms/billing/recharges")
                        .header("Authorization", "Bearer " + bearerA)
                        .header("Idempotency-Key", key)
                        .param("customerId", String.valueOf(a.getId()))
                        .param("account", adminA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\":\"USD\",\"amount\":99,\"serialNo\":\"BANK-" + n
                                + "\",\"voucherRef\":\"V-" + n + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"));
        assertEquals(1, rechargeOrderRepository
                .findByTenantIdAndCustomerIdOrderByIdAsc(tid, a.getId()).size());

        // 未携带幂等键：维持原口径，每次提交各落一单
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/oms/billing/recharges")
                            .header("Authorization", "Bearer " + bearerA)
                            .param("customerId", String.valueOf(a.getId()))
                            .param("account", adminA)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk());
        }
        assertEquals(3, rechargeOrderRepository
                .findByTenantIdAndCustomerIdOrderByIdAsc(tid, a.getId()).size());
    }
}
