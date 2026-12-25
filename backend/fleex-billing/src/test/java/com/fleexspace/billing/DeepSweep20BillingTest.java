package com.fleexspace.billing;

import com.fleexspace.billing.service.BillingFeeDocumentEnricher;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayLine;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.PutawayLineRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 深挖二十轮·计费接续（§144 登记：重算/成本侧补收口径未同步 §142）：
 * 生成侧主单基数扣补收计划量、补充单按补收量（§142 已修）；但事实重建
 * rebuildFacts 不分主单/补充单，一律按行实收全量——成本侧重演与重新计费
 * 把补收量在主单与补充单双收（补充单甚至按全单实收）。本轮重建同口径：
 * 主单 = 实收 − 补收计划量；补充单 = 对应补收上架单计划量、箱数 0。
 */
class DeepSweep20BillingTest extends AbstractBillingTest {

    @Autowired
    private BillingFeeDocumentEnricher enricher;
    @Autowired
    private InboundOrderRepository inboundOrderRepository;
    @Autowired
    private InboundLineRepository inboundLineRepository;
    @Autowired
    private PutawayOrderRepository putawayOrderRepository;
    @Autowired
    private PutawayLineRepository putawayLineRepository;

    @Test
    void rebuildFacts_topupNotDoubleCounted_mainAndSupplementary() {
        WarehouseFixture fx = newWarehouseFixture("W2001");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU2001-A", "0.5", "10", "8", "5");

        InboundOrder order = new InboundOrder();
        order.setTenantId(TENANT);
        order.setDocNo("IB2001");
        order.setCustomerId(customer.getId());
        order.setWarehouseId(fx.warehouse().getId());
        order.setArrivalType(InboundOrder.ArrivalType.CARTON);
        order = inboundOrderRepository.save(order);

        InboundLine line = new InboundLine();
        line.setTenantId(TENANT);
        line.setInboundOrderId(order.getId());
        line.setProductId(product.getId());
        line.setForecastQty(7);
        line.setReceivedQty(10); // 补收 3 已并入实收
        inboundLineRepository.save(line);

        PutawayOrder topup = new PutawayOrder();
        topup.setTenantId(TENANT);
        topup.setDocNo("PAS2001-TOPUP");
        topup.setInboundOrderId(order.getId());
        topup.setTopup(true);
        topup = putawayOrderRepository.save(topup);

        PutawayLine topupLine = new PutawayLine();
        topupLine.setTenantId(TENANT);
        topupLine.setPutawayOrderId(topup.getId());
        topupLine.setProductId(product.getId());
        topupLine.setPlannedQty(3);
        topupLine.setDoneQty(3);
        putawayLineRepository.save(topupLine);

        FeeDocument main = new FeeDocument();
        main.setTenantId(TENANT);
        main.setSourceType(FeeDocument.SourceType.INBOUND);
        main.setSourceId(order.getId());
        main.setSourceRef(order.getDocNo());
        main.setCustomerId(customer.getId());
        main.setWarehouseId(fx.warehouse().getId());
        main.setBusinessDate(java.time.LocalDate.of(2026, 1, 15));
        var mainFacts = enricher.rebuildFacts(main);
        assertNotNull(mainFacts);
        assertEquals(7, mainFacts.facts().qty(), "主单重建基数须扣补收计划量（10−3）");
        assertEquals(java.time.LocalDate.of(2026, 1, 15), mainFacts.facts().businessDate(),
                "重建事实业务日须为单据业务日，不随重算日漂移");

        FeeDocument supplementary = new FeeDocument();
        supplementary.setTenantId(TENANT);
        supplementary.setSourceType(FeeDocument.SourceType.INBOUND);
        supplementary.setSourceId(order.getId());
        supplementary.setSourceRef(topup.getDocNo());
        supplementary.setSupplementary(true);
        supplementary.setCustomerId(customer.getId());
        supplementary.setWarehouseId(fx.warehouse().getId());
        var suppFacts = enricher.rebuildFacts(supplementary);
        assertNotNull(suppFacts);
        assertEquals(3, suppFacts.facts().qty(), "补充单重建基数须为补收量，不得按全单实收");
        assertEquals(0, suppFacts.facts().boxQty(), "补充单箱数事实为 0（§142 生成侧同口径）");

        // 无应付方案转未计成本：旧成本额须清零，不呈现陈旧成本
        main.setCostTotalAmount(new java.math.BigDecimal("99.0000"));
        main.setCostStatus(FeeDocument.CostStatus.CALCULATED);
        enricher.enrichCostSide(main, OPERATOR);
        assertEquals(FeeDocument.CostStatus.NOT_CALCULATED, main.getCostStatus());
        assertNull(main.getCostTotalAmount(), "未计成本时成本额须清零");
    }
}
