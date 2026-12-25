package com.fleexspace.billing;

import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundOrder;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十三轮·生成侧物流费未定价落点（backend/README §147，§145 登记）：
 * 此前生成侧 UNZONED/OVERWEIGHT 静默丢物流费行、费用单照常 BILLED 过账
 * （提交校验覆盖源为全租户并集、校验/生成计费重不同源、提交后改配置三路
 * 均可达），物流费永久漏收无落点。现生成时复算状态：未定价保留方案落痕
 * 与操作费行、不转 BILLED 不过账、落 FREIGHT_UNPRICED 预警；配置修正后
 * 重新计费全额过账出清。TDD 先红后绿。
 */
class DeepSweep23FreightUnpricedTest extends AbstractWp09Test {

    @Test
    void unzonedAtGeneration_unbilledWithWarning_recalcAfterFixBills() {
        var fx = newWarehouseFixture("D23U");
        Customer c = customerWithBalance("1000");
        PricingPlan plan = qsPlan(c, fx, "QS-D23U");
        Product p = newProduct(c, "SKU-D23U", "0.5", "10", "10", "10");
        stockUp(fx, c, p, 10, "D23U-SEED");
        OutboundOrder order = newOrder(fx, c, p, 2, "90210");
        var submit = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(com.fleexspace.outbound.service.OutboundService.SubmitOutcome.SUBMITTED,
                submit.outcome(), submit.message());
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        // 提交后分区配置被改（分区行删除）：生成时点 UNZONED
        var freight = freightRepository.findByTenantIdOrderByIdAsc(TENANT).stream()
                .filter(f -> CHANNEL.equals(f.getChannelCode()))
                .reduce((a, b) -> b).orElseThrow();
        var zoneRows = zoneRowRepository.findByTenantIdAndFreightIdOrderBySortOrderAsc(TENANT, freight.getId());
        zoneRowRepository.deleteAll(zoneRows);
        zoneRowRepository.flush();

        outboundService.quickOutbound(TENANT, order.getId(), OPERATOR);
        FeeDocument doc = feeDocOf(order);
        assertEquals(FeeDocument.Status.UNBILLED, doc.getStatus(),
                "未定价费用单不得转 BILLED: " + doc.getDocNo());
        assertNull(doc.getSettlementAmount(), "未定价不得落结算额");
        assertEquals(plan.getId(), doc.getPlanId(), "方案落痕保留");
        assertTrue(doc.getLines().stream().anyMatch(l -> l.getAmount().signum() > 0),
                "操作费行保留");
        assertTrue(warningEventService.listByCustomer(TENANT, c.getId()).stream()
                        .anyMatch(w -> "FREIGHT_UNPRICED".equals(w.getWarningType())
                                && w.getMessage().contains(doc.getDocNo())),
                "须落 FREIGHT_UNPRICED 预警绑费用单号");
        Customer after = customerRepository.findById(c.getId()).orElseThrow();
        assertEquals(0, new BigDecimal("1000").compareTo(after.getBalances().get("USD")),
                "未定价不得过账扣款");

        // 配置修正（恢复分区行）后重新计费出清：BILLED + 物流费行齐 + 过账
        zoneRows.forEach(r -> r.setId(null));
        zoneRowRepository.saveAll(zoneRows);
        var task = recalculationService.recalculate(TENANT, doc.getId(), OPERATOR);
        assertEquals(com.fleexspace.billing.domain.AsyncTask.Status.SUCCESS, task.getStatus());
        FeeDocument billed = feeDocumentRepository.findById(doc.getId()).orElseThrow();
        assertEquals(FeeDocument.Status.BILLED, billed.getStatus());
        assertTrue(billed.getSettlementAmount().signum() > 0);
        Customer charged = customerRepository.findById(c.getId()).orElseThrow();
        assertTrue(charged.getBalances().get("USD").compareTo(new BigDecimal("1000")) < 0,
                "重新计费后应过账扣款");
    }
}
