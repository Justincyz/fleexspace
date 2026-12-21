package com.fleexspace.app;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningRuleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖八轮·后端：审计完整性。实锤：充值修正/审核/驳回（资金入账）、
 * 报价方案创建/审核/废弃/改有效期/挂费用项、费用项创建/更新（计费配置）、
 * 预警规则创建/更新/启停/删除（AuditService.classify 已预留 WARNING_RULE
 * 分类却无写入方）、处置状态创建/更新（计费动作绑定）均无审计留痕，
 * 与账单四动作（深挖四轮）、通用费用、选仓配置口径不一致。
 * detail 不得落银行流水号与预警 webhook 目标原文。
 */
@AutoConfigureMockMvc
class DeepSweep8AuditCompletenessTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired RechargeService rechargeService;
    @Autowired PricingPlanService planService;
    @Autowired FeeItemService feeItemService;
    @Autowired WarningRuleService warningRuleService;
    @Autowired DispositionStateService dispositionStateService;
    @Autowired AuditLogRepository auditLogRepository;

    private long auditCount(long tid, String action) {
        return auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, action).size();
    }

    private Customer newCustomer(long tid, int n) {
        String account = "d8cust" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "深挖八客户" + n, "D8 Co.", "US", account, "Init#9kQ2xYz",
                account + "@example.com", "13800008888", true, Set.of(),
                account + "@example.com", "13800008888"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        return c;
    }

    @Test
    void rechargeMoneyActions_leaveAuditTrailWithoutSerial() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D8R-" + n, "深挖八充值租户" + n, "5PAE").getId();
        Customer c = newCustomer(tid, n);
        RechargeOrder order = rechargeService.submit(tid, c.getId(), "USD",
                new BigDecimal("100.0000"), "BANK-SERIAL-D8-" + n, null, "cust");
        rechargeService.correctBeforeAudit(tid, order.getId(), new BigDecimal("101.0000"), null, "omp-op");
        rechargeService.approve(tid, order.getId(), "omp-op");
        RechargeOrder second = rechargeService.submit(tid, c.getId(), "USD",
                new BigDecimal("5.0000"), "BANK-SERIAL-D8B-" + n, null, "cust");
        rechargeService.reject(tid, second.getId(), "凭证不清", "omp-op");

        assertEquals(1, auditCount(tid, "RECHARGE_CORRECTED"));
        assertEquals(1, auditCount(tid, "RECHARGE_APPROVED"));
        assertEquals(1, auditCount(tid, "RECHARGE_REJECTED"));
        String details = auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(
                        tid, "RECHARGE_APPROVED").get(0).getDetail();
        assertTrue(details.contains("101"), "审计应含入账金额: " + details);
        assertFalse(details.contains("BANK-SERIAL"), "审计不得落银行流水号: " + details);
    }

    @Test
    void pricingPlanAndFeeItemConfig_leaveAuditTrail() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D8P-" + n, "深挖八方案租户" + n, "5PAE").getId();
        Customer c = newCustomer(tid, n);
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D8WH" + n);
        w.setName("深挖八仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);

        FeeItem item = new FeeItem();
        item.setName("深挖八操作费" + n);
        item.setCategory(FeeItem.Category.INBOUND_OPERATION);
        item.setCalcVariable(FeeItem.CalcVariable.QTY);
        item.setApplicableChannels(new java.util.HashSet<>(Set.of(FeeItem.ALL_CHANNELS)));
        List<FeeItemService.RuleDraft> rules = List.of(new FeeItemService.RuleDraft(
                List.of(), List.of(new FeeItemService.TierDraft(
                        BigDecimal.ZERO, null, new BigDecimal("0.8000")))));
        item = feeItemService.createFeeItem(tid, item, rules, "omp-op");
        item.setName("深挖八操作费改" + n);
        feeItemService.updateFeeItem(tid, item.getId(), item, rules, "omp-op");

        PricingPlan plan = new PricingPlan();
        plan.setCode("D8-PLAN-" + n);
        plan.setName("深挖八方案" + n);
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(c.getId());
        plan.setWarehouseId(w.getId());
        plan.setCurrency("USD");
        plan.setValidFrom(LocalDate.of(2026, 1, 1));
        plan.setValidTo(LocalDate.of(2026, 12, 31));
        plan = planService.createPlan(tid, plan, "omp-op");
        planService.attachFeeItem(tid, plan.getId(), item.getId(), null, null, null, false, "omp-op");
        planService.approvePlan(tid, plan.getId(), "omp-op");
        planService.updateValidity(tid, plan.getId(),
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 6, 30), false, "omp-op");
        planService.discardPlan(tid, plan.getId(), true, "omp-op");

        assertEquals(1, auditCount(tid, "FEE_ITEM_CREATED"));
        assertEquals(1, auditCount(tid, "FEE_ITEM_UPDATED"));
        assertEquals(1, auditCount(tid, "PRICING_PLAN_CREATED"));
        assertEquals(1, auditCount(tid, "PRICING_PLAN_FEE_ITEM_ATTACHED"));
        assertEquals(1, auditCount(tid, "PRICING_PLAN_APPROVED"));
        assertEquals(1, auditCount(tid, "PRICING_PLAN_VALIDITY_UPDATED"));
        assertEquals(1, auditCount(tid, "PRICING_PLAN_DISCARDED"));
    }

    @Test
    void warningRuleAndDispositionState_leaveAuditTrailWithoutWebhookTarget() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D8W-" + n, "深挖八预警租户" + n, "5PAE").getId();
        String webhook = "https://qyapi.example.com/cgi-bin/webhook/send?key=D8-SECRET-" + n;
        WarningRule rule = warningRuleService.create(tid, new WarningRuleService.SaveCommand(
                "深挖八预警" + n, WarningRule.RemindType.WECOM_WEBHOOK, webhook,
                List.of(new WarningConditionSpec(WarningCondition.INBOUND_PUTAWAY_TIMEOUT, 24)),
                true), "omp-op");
        warningRuleService.update(tid, rule.getId(), new WarningRuleService.SaveCommand(
                "深挖八预警改" + n, WarningRule.RemindType.WECOM_WEBHOOK, null,
                List.of(new WarningConditionSpec(WarningCondition.INBOUND_PUTAWAY_TIMEOUT, 48)),
                true), "omp-op");
        warningRuleService.setEnabled(tid, rule.getId(), false, "omp-op");
        warningRuleService.delete(tid, rule.getId(), "omp-op");

        DispositionState state = dispositionStateService.create(tid, "D8_GRADE_B", "深挖八 B 级",
                DispositionState.ActionType.PUTAWAY_DEFECTIVE, DispositionState.TargetPart.DEFECTIVE,
                "D8_QTY", false, 10, "omp-op");
        dispositionStateService.update(tid, state.getId(), null, "D8_QTY_V2", null, null, null, "omp-op");

        assertEquals(1, auditCount(tid, "WARNING_RULE_CREATED"));
        assertEquals(1, auditCount(tid, "WARNING_RULE_UPDATED"));
        assertEquals(1, auditCount(tid, "WARNING_RULE_ENABLED_CHANGED"));
        assertEquals(1, auditCount(tid, "WARNING_RULE_DELETED"));
        assertEquals(1, auditCount(tid, "DISPOSITION_STATE_CREATED"));
        assertEquals(1, auditCount(tid, "DISPOSITION_STATE_UPDATED"));
        String createdDetail = auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(
                tid, "WARNING_RULE_CREATED").get(0).getDetail();
        assertFalse(createdDetail.contains("D8-SECRET"),
                "审计不得落 webhook 目标原文: " + createdDetail);
    }

    /** 错误码一致性：未知路径/方法不支持/媒体类型不支持不得漏 Spring 默认错误体，统一信封。 */
    @Test
    void frameworkErrors_useUnifiedEnvelope() throws Exception {
        mockMvc.perform(get("/api/omp/no-such-surface-d8").header("X-Tenant-Id", 1L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(delete("/api/omp/announcements").header("X-Tenant-Id", 1L))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/api/omp/announcements").header("X-Tenant-Id", 1L)
                        .contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
