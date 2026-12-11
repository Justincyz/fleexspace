package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.ChannelCoverage;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.platform.service.OmsAccountService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * OMS 出库多行建单包·计费腿（backend/README §69）：多行单出库完成时费用单由全部
 * 订单行共同驱动——操作费 QTY 变量取全行件数合计、SKU_KIND_COUNT 取行种数，
 * 逐条金额与费用单总额勾稽（偏差容忍 0，沿黄金口径）。
 */
class MultiLineOutboundFeeTest extends AbstractBillingTest {

    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private OutboundService outboundService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private ChannelCoverageRepository coverageRepository;
    @Autowired
    private OmsAccountService omsAccountService;

    private FeeItem attach(PricingPlan plan, FeeItem item, List<FeeItemService.RuleDraft> rules) {
        FeeItem saved = feeItemService.createFeeItem(TENANT, item, rules, OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), saved.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
        return saved;
    }

    @Test
    void multiLineOutbound_feeDocDrivenByAllLines() {
        var fx = newWarehouseFixture("W731");
        Customer c = newCustomer();
        c.getBalances().put("USD", bd("100"));
        c = customerRepository.save(c);
        omsAccountService.createAdminAccount(TENANT, c.getId(), c.getAdminAccount(),
                "Wp07Init!234", "wp07@example.com", "18900000001");
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-731-A");
        // 出库操作费：$1/件（QTY = 全行件数合计）
        attach(plan, feeItem("出库操作费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, "1")))));
        // 出库品类费：$2/种（SKU_KIND_COUNT = 行种数）
        attach(plan, feeItem("出库品类费", FeeItem.Category.OUTBOUND_OPERATION,
                        FeeItem.CalcVariable.SKU_KIND_COUNT),
                List.of(rule(List.of(tier(null, null, "2")))));

        Product a = newProduct(c, "SKU-731-A", "0.5", "10", "8", "5");
        Product b = newProduct(c, "SKU-731-B", "0.5", "10", "8", "5");
        ChannelCoverage coverage = new ChannelCoverage();
        coverage.setTenantId(TENANT);
        coverage.setChannelCode("USPS");
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(bd("70"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy(OPERATOR);
        coverage.setUpdatedBy(OPERATOR);
        coverageRepository.save(coverage);
        for (Product p : List.of(a, b)) {
            inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                    c.getId(), fx.warehouse().getId(), p.getId(), fx.positiveLocation().getId(),
                    LocalDate.now(), null, Inventory.Quality.POSITIVE, 10, "TEST",
                    "SEED-731-" + p.getSku()), OPERATOR);
        }

        // 多行建单：A×2 + B×3
        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                c.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(a.getId(), 2),
                        new OutboundService.LineSpec(b.getId(), 3))),
                c.getAdminAccount(), OMS_OPERATOR);
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.quickOutbound(TENANT, order.getId(), OPERATOR);

        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId());
        assertEquals(1, docs.size());
        FeeDocument doc = docs.get(0);
        Map<String, FeeDocumentLine> byName = doc.getLines().stream()
                .collect(Collectors.toMap(FeeDocumentLine::getFeeItemName, l -> l));
        // 操作费：(2+3) 件 × $1 = 5.0000，量 = 5（两行件数合计驱动）
        assertEquals(5, byName.get("出库操作费").getQty());
        assertEquals(0, bd("5.0000").compareTo(byName.get("出库操作费").getAmount()));
        // 品类费：2 种 × $2 = 4.0000，量 = 2（行种数驱动）
        assertEquals(2, byName.get("出库品类费").getQty());
        assertEquals(0, bd("4.0000").compareTo(byName.get("出库品类费").getAmount()));
        // 总额勾稽：5.0000 + 4.0000 = 9.0000
        assertEquals(0, bd("9.0000").compareTo(doc.getTotalAmount()));
    }
}
