package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightZoneRow;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.billing.freight.repo.FreightZoneRowRepository;
import com.fleexspace.billing.freight.repo.PlanFreightRepository;
import com.fleexspace.billing.service.BalanceLedgerService;
import com.fleexspace.billing.service.BalanceWarningService;
import com.fleexspace.billing.service.BillService;
import com.fleexspace.billing.service.BillingSettingsService;
import com.fleexspace.billing.service.FeeDocumentAdjustmentService;
import com.fleexspace.billing.service.FeeDocumentRecalculationService;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.billing.service.TaskCenterService;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundExceptionRepository;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.outbound.service.WaveService;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.WarningEventService;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * WP-09 测试基类：QS 式方案夹具（物流费段价 5/8/12/20 + 续重 2/kg 至 70kg、燃油 10%、
 * 出库操作费 $1/件）——与 TC-WP09-001/002 黄金锚点同源构成（F-01 = 5 + 0.5 + 1 = 6.5000；
 * F-02 HEAVY 35kg = 段封顶 20 + 续重 5×2 + 燃油 3 + 操作费 1 = 34.0000）。
 */
public abstract class AbstractWp09Test extends AbstractBillingTest {

    protected static final String CHANNEL = "USPS";

    @Autowired
    protected FeeDocumentRepository feeDocumentRepository;
    @Autowired
    protected InventoryService inventoryService;
    @Autowired
    protected OutboundService outboundService;
    @Autowired
    protected ReviewService reviewService;
    @Autowired
    protected WaveService waveService;
    @Autowired
    protected OmsAccountService omsAccountService;
    @Autowired
    protected FreightRepository freightRepository;
    @Autowired
    protected FreightZoneRowRepository zoneRowRepository;
    @Autowired
    protected FreightBandRepository bandRepository;
    @Autowired
    protected PlanFreightRepository planFreightRepository;
    @Autowired
    protected BillService billService;
    @Autowired
    protected BalanceLedgerService ledgerService;
    @Autowired
    protected TaskCenterService taskCenterService;
    @Autowired
    protected FeeDocumentAdjustmentService adjustmentService;
    @Autowired
    protected FeeDocumentRecalculationService recalculationService;
    @Autowired
    protected RechargeService rechargeService;
    @Autowired
    protected CustomerService customerService;
    @Autowired
    protected BalanceWarningService balanceWarningService;
    @Autowired
    protected WarningEventService warningEventService;
    @Autowired
    protected InboundService inboundService;
    @Autowired
    protected PutawayService putawayService;
    @Autowired
    protected InboundLineRepository inboundLineRepository;
    @Autowired
    protected RentService rentService;
    @Autowired
    protected BillingSettingsService billingSettingsService;
    @Autowired
    protected AuditLogRepository auditLogRepository;
    @Autowired
    protected OutboundExceptionRepository exceptionRepository;

    // ---------- 夹具 ----------

    protected Customer customerWithBalance(String usd) {
        Customer c = newCustomer();
        if (usd != null) {
            c.getBalances().put("USD", bd(usd));
            c = customerRepository.save(c);
        }
        omsAccountService.createAdminAccount(TENANT, c.getId(), c.getAdminAccount(),
                "Wp09Init!234", "wp09@example.com", "18900000009");
        return c;
    }

    /** QS 式应收方案：燃油 10%（方案级）+ 出库操作费 $1/件 + QS 物流费（渠道 USPS）。 */
    protected PricingPlan qsPlan(Customer c, WarehouseFixture fx, String code) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(code);
        plan.setName(code + "方案");
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(c.getId());
        plan.setWarehouseId(fx.warehouse().getId());
        plan.setCurrency("USD");
        // 相对日期有效期（深挖九十轮附带修复跨年夹具腐烂，同 AbstractBillingTest）
        plan.setValidFrom(LocalDate.now().minusYears(1));
        plan.setValidTo(LocalDate.now().plusYears(5));
        plan.setFuelPct(bd("10"));
        plan = planService.createPlan(TENANT, plan, OPERATOR);
        plan = planService.approvePlan(TENANT, plan.getId(), OPERATOR);
        attachOpFee(plan, "1");
        qsFreight(plan, CHANNEL, "5");
        return plan;
    }

    protected void attachOpFee(PricingPlan plan, String pricePerPiece) {
        FeeItem item = feeItemService.createFeeItem(TENANT,
                feeItem("出库操作费", FeeItem.Category.OUTBOUND_OPERATION, FeeItem.CalcVariable.QTY),
                List.of(rule(List.of(tier(null, null, pricePerPiece)))), OPERATOR);
        planService.attachFeeItem(TENANT, plan.getId(), item.getId(),
                PlanFeeItem.AdjustmentType.NONE, null, PlanFeeItem.AdjustmentInput.LITERAL, true, OPERATOR);
    }

    /** QS 物流费：Z1 = 90000-99999；段 (0,1]=firstBandPrice、(1,5]=8、(5,10]=12、(10,30]=20；续重 2/kg 至 70。 */
    protected Freight qsFreight(PricingPlan plan, String channel, String firstBandPrice) {
        Freight f = new Freight();
        f.setTenantId(TENANT);
        f.setName("QS物流费");
        f.setChannelCode(channel);
        f.setMethod(FreightMethod.BAND_TOTAL);
        f.setUnitSystem(WeightUnit.KG);
        f.setDivisor(5000);
        f.setOverageUnitPrice(bd("2"));
        f.setOverageMaxWeight(bd("70"));
        f.setCreatedBy(OPERATOR);
        f.setUpdatedBy(OPERATOR);
        f = freightRepository.save(f);
        PlanFreight link = new PlanFreight();
        link.setTenantId(TENANT);
        link.setPlanId(plan.getId());
        link.setFreightId(f.getId());
        link.setCreatedBy(OPERATOR);
        link.setUpdatedBy(OPERATOR);
        planFreightRepository.save(link);
        FreightZoneRow row = new FreightZoneRow();
        row.setTenantId(TENANT);
        row.setFreightId(f.getId());
        row.setZoneCode("Z1");
        row.setZipFrom("90000");
        row.setZipTo("99999");
        row.setCreatedBy(OPERATOR);
        row.setUpdatedBy(OPERATOR);
        zoneRowRepository.save(row);
        band(f, "1", firstBandPrice);
        band(f, "5", "8");
        band(f, "10", "12");
        band(f, "30", "20");
        return f;
    }

    protected void band(Freight f, String end, String price) {
        FreightBand b = new FreightBand();
        b.setTenantId(TENANT);
        b.setOwnerType(FreightBand.OwnerType.FREIGHT);
        b.setOwnerId(f.getId());
        b.setZoneCode("Z1");
        b.setEndWeight(bd(end));
        b.setPrice(bd(price));
        b.setCreatedBy(OPERATOR);
        b.setUpdatedBy(OPERATOR);
        bandRepository.save(b);
    }

    protected void stockUp(WarehouseFixture fx, Customer c, Product p, int qty, String seedRef) {
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                c.getId(), fx.warehouse().getId(), p.getId(), fx.positiveLocation().getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, qty, "TEST", seedRef), OPERATOR);
    }

    protected OutboundOrder newOrder(WarehouseFixture fx, Customer c, Product p, int qty, String zip) {
        return outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                c.getId(), fx.warehouse().getId(), CHANNEL,
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", zip, "USD", null,
                List.of(new OutboundService.LineSpec(p.getId(), qty))),
                c.getAdminAccount(), OMS_OPERATOR);
    }

    /** 快捷出库全链（复核 → 快捷出库），返回生成的费用单。 */
    protected FeeDocument runOutboundQuick(WarehouseFixture fx, Customer c, Product p, int qty, String zip) {
        OutboundOrder order = newOrder(fx, c, p, qty, zip);
        var submit = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, submit.outcome(), submit.message());
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.quickOutbound(TENANT, order.getId(), OPERATOR);
        return feeDocOf(order);
    }

    protected FeeDocument feeDocOf(OutboundOrder order) {
        List<FeeDocument> docs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId());
        assertEquals(1, docs.size());
        return docs.get(0);
    }

    protected BigDecimal balance(Customer c) {
        return ledgerService.balanceOf(TENANT, c.getId(), "USD");
    }

    protected void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), "期望 " + expected + " 实际 " + actual);
    }
}
