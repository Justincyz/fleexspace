package com.fleexspace.app;

import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.repo.PricingPlanRepository;
import com.fleexspace.billing.service.FeeDocumentRecalculationService;
import com.fleexspace.billing.service.TaskCenterService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningRuleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖四十三轮：① 出站 SSRF 防护（§149 登记 callbackUrl SSRF + 预警
 * webhook SSRF——两保存面此前只查 https 前缀/不查，服务端向任意内网
 * 地址 POST）；② 重算意外异常落任务中心（§149 登记——此前意外异常
 * 整事务回滚且任务中心无记录，运营无落点）。TDD 先红后绿。
 */
class DeepSweep43Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired WarningRuleService warningRuleService;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired FeeDocumentRepository feeDocumentRepository;
    @Autowired PricingPlanRepository planRepository;
    @Autowired FeeDocumentRecalculationService recalculationService;
    @Autowired TaskCenterService taskCenterService;

    @Test
    void ssrfSaveFaces_rejectPrivateTargets() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D43-" + n, "深挖四十三租户" + n, "5PAE").getId();

        // 预警 webhook 指向云元数据地址：保存期明示拒绝
        assertThrows(BizException.class, () -> warningRuleService.create(tid,
                new WarningRuleService.SaveCommand("元数据探针" + n,
                        WarningRule.RemindType.WECOM_WEBHOOK,
                        "https://169.254.169.254/latest/meta-data/",
                        List.of(new WarningConditionSpec(
                                WarningCondition.WORK_TICKET_SLA_TIMEOUT, 24)), true), "op"),
                "webhook 指向链路本地元数据地址须拒绝");
        // 预警 webhook 指向回环：拒绝
        assertThrows(BizException.class, () -> warningRuleService.create(tid,
                new WarningRuleService.SaveCommand("回环探针" + n,
                        WarningRule.RemindType.WECOM_WEBHOOK,
                        "https://127.0.0.1:18080/hook",
                        List.of(new WarningConditionSpec(
                                WarningCondition.WORK_TICKET_SLA_TIMEOUT, 24)), true), "op"),
                "webhook 指向回环须拒绝");

        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE8" + String.format("%02d", n));
        c.setName("SSRF客户" + n);
        c.setAdminAccount("d43cust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c = customerRepository.save(c);
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D43WH" + n);
        w.setName("SSRF仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w = warehouseRepository.save(w);

        long customerId = c.getId();
        long warehouseId = w.getId();
        // ERP callbackUrl 指向内网：创建期明示拒绝
        assertThrows(BizException.class, () -> connectionService.create(tid,
                new IntegrationConnectionService.CreateConnectionCommand(customerId,
                        "ERP-D43-" + n, IntegrationCanonical.Environment.PRODUCTION,
                        List.of(warehouseId), false,
                        "http://192.168.1.10:8080/callback", null), "op"),
                "callbackUrl 指向内网须拒绝");
        // 公网 https 正常放行（保存期不做 DNS 解析，发送期复检）
        var conn = connectionService.create(tid,
                new IntegrationConnectionService.CreateConnectionCommand(customerId,
                        "ERP-D43-OK-" + n, IntegrationCanonical.Environment.PRODUCTION,
                        List.of(warehouseId), false,
                        "https://erp.example.com/callback", null), "op");
        assertTrue(conn.getId() != null);
        // 更新面同口径：改指向回环拒绝
        assertThrows(BizException.class, () -> connectionService.updateSettings(tid,
                conn.getId(), null, "http://localhost:18080/callback", null, "op"),
                "callbackUrl 更新指向回环须拒绝");
    }

    @Test
    void recalculate_unexpectedFailure_landsInTaskCenter() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D43R-" + n, "深挖四十三重算租户" + n, "5PAE").getId();
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE7" + String.format("%02d", n));
        c.setName("重算客户" + n);
        c.setAdminAccount("d43rcust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c = customerRepository.save(c);
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D43RWH" + n);
        w.setName("重算仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w = warehouseRepository.save(w);

        PricingPlan plan = new PricingPlan();
        plan.setTenantId(tid);
        plan.setCode("D43-PLAN-" + n);
        plan.setName("重算方案" + n);
        plan.setCustomerId(c.getId());
        plan.setWarehouseId(w.getId());
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setStatus(PricingPlan.Status.APPROVED);
        plan.setCurrency("USD");
        plan.setValidFrom(LocalDate.now().minusDays(30));
        plan.setValidTo(LocalDate.now().plusDays(30));
        planRepository.save(plan);

        FeeDocument doc = new FeeDocument();
        doc.setTenantId(tid);
        doc.setDocNo("D43-FEE-" + n);
        doc.setSourceType(FeeDocument.SourceType.INBOUND);
        doc.setSourceId(42L);
        doc.setCustomerId(c.getId());
        doc.setWarehouseId(w.getId());
        doc.setTotalAmount(new BigDecimal("1.0000"));
        doc.setSettlementAmount(new BigDecimal("1.0000"));
        doc.setCurrency("USD");
        doc.setStatus(FeeDocument.Status.BILLED);
        // businessDate 缺失（存量坏数据）：resolvePlan covers(null) 意外异常
        doc = feeDocumentRepository.save(doc);

        AsyncTask task = recalculationService.recalculate(tid, doc.getId(), "op");
        assertEquals(AsyncTask.Status.FAILED, task.getStatus(),
                "意外异常须落任务中心 FAILED，不抛给调用方且不无痕回滚");
        assertTrue(task.getFailureReason() != null && !task.getFailureReason().isBlank());
        assertEquals(1, taskCenterService.listTasks(tid, AsyncTask.Type.RECALCULATION).size(),
                "任务中心须有且仅有一条重算失败记录");
    }
}
