package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.outbound.service.WaveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-05 出库主链：端到端（建单→提交锁定→波次→拣货→复核→打包→出库扣减→费用单结构）、
 * 提交门槛（H02/J10 口径）、次品不可选（TC-WP05-002）、快捷出库、草稿取消。
 */
class OutboundChainTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private WaveService waveService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private OutboundOrder newOrder(Customer customer, WarehouseFixture fx, Product product, int qty,
                                   String zip) {
        return outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", zip, "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), qty))),
                customer.getAdminAccount(), OMS_OPERATOR);
    }

    private Inventory positiveRow(Customer customer, WarehouseFixture fx, Product product) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId())
                .stream().filter(r -> r.getQuality() == Inventory.Quality.POSITIVE).findFirst().orElseThrow();
    }

    // ---------------------------------------------------------------- 端到端主链

    @Test
    void happyPath_submitLocks_wavePickReviewPack_completeDeductsAndCreatesFeeDoc() {
        WarehouseFixture fx = newWarehouseFixture("W501");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU501-A", "BC501A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = newOrder(customer, fx, product, 2, "90210");
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, result.outcome());

        // 锁定时点 = 同步 WMS 待处理：可用 10→8、锁定 2、总量不变（扣减不在此时）
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(10, row.getQtyTotal());
        assertEquals(8, row.getQtyAvailable());
        assertEquals(2, row.getQtyLocked());
        OutboundOrder submitted = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING, submitted.getOmsStatus());
        assertEquals(OutboundOrder.WmsStatus.PENDING, submitted.getWmsStatus());
        assertEquals(new BigDecimal("1.000"), submitted.getBillingWeightKg());

        // 波次 → 拣货 → 待复核
        var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PICKING,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getWmsStatus());
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PENDING_REVIEW,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getWmsStatus());

        // 复核（扫条码逐件）→ 打包 2 包 → 待出库
        reviewService.scanItem(TENANT, order.getId(), "BC501A", ReviewService.EntryChannel.SCAN, OPERATOR);
        reviewService.scanItem(TENANT, order.getId(), "BC501A", ReviewService.EntryChannel.SCAN, OPERATOR);
        List<OutboundParcel> parcels = outboundService.pack(TENANT, order.getId(), List.of(
                new OutboundService.ParcelSpec(new BigDecimal("0.5"), new BigDecimal("10"),
                        new BigDecimal("8"), new BigDecimal("5"), "TRK501-1"),
                new OutboundService.ParcelSpec(new BigDecimal("0.5"), new BigDecimal("10"),
                        new BigDecimal("8"), new BigDecimal("5"), "TRK501-2")), OPERATOR);
        assertEquals(2, parcels.size());
        assertEquals(1, parcels.get(0).getParcelNo());
        assertEquals(2, parcels.get(1).getParcelNo());

        // 出库完成：扣减时点在此（总量 10→8、锁定清零），费用单同刻生成（结构/时点，金额走接缝）
        outboundService.completeOutbound(TENANT, order.getId(), OPERATOR);
        Inventory after = positiveRow(customer, fx, product);
        assertEquals(8, after.getQtyTotal());
        assertEquals(8, after.getQtyAvailable());
        assertEquals(0, after.getQtyLocked());
        OutboundOrder shipped = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.OmsStatus.SHIPPED, shipped.getOmsStatus());
        assertEquals(OutboundOrder.WmsStatus.SHIPPED, shipped.getWmsStatus());

        List<FeeDocument> feeDocs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId());
        assertEquals(1, feeDocs.size());
        assertEquals(FeeDocument.Status.UNBILLED, feeDocs.get(0).getStatus());
        assertEquals(order.getDocNo(), feeDocs.get(0).getSourceDocNo());

        // OMS 视图：包裹维度可见（2 包均已出库）、无异常
        OutboundService.OmsOrderView view = outboundService.getOmsView(TENANT, order.getId());
        assertEquals(2, view.parcels().size());
        assertTrue(view.parcels().stream().allMatch(p -> p.getStatus() == OutboundParcel.Status.SHIPPED));
        assertTrue(view.exceptions().isEmpty());
    }

    // ---------------------------------------------------------------- 提交门槛（H02/J10 口径）

    @Test
    void gate_orderableNotPositive_blocksWithExplicitReason() {
        WarehouseFixture fx = newWarehouseFixture("W502");
        Customer customer = newCustomer();
        customer.getBalances().put("USD", new BigDecimal("-5.0000"));
        customerRepository.save(customer);
        Product product = newProduct(customer, "SKU502-A", "BC502A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = newOrder(customer, fx, product, 1, "90210");
        BizException ex = assertThrows(BizException.class,
                () -> outboundService.submit(TENANT, order.getId(), OMS_OPERATOR));
        assertEquals(ErrorCode.ORDERABLE_INSUFFICIENT, ex.errorCode());
        assertTrue(ex.getMessage().contains("可下单金额不足"));
        // 未锁定、未同步
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(5, row.getQtyAvailable());
        assertEquals(0, row.getQtyLocked());
    }

    @Test
    void gate_orderablePositive_submitsWithoutCheckingOrderAmount_h02Caliber() {
        WarehouseFixture fx = newWarehouseFixture("W503");
        Customer customer = newCustomer();
        customer.getBalances().put("USD", new BigDecimal("31.6000"));
        customerRepository.save(customer);
        // HEAVY 类大件：领星 H02 场景试算 112 > 余额 31.6 仍照常提交——本包门槛不核本单费用
        Product heavy = newProduct(customer, "SKU503-H", "BC503H", "35", "30", "20", "17");
        stockPositive(fx, customer, heavy, 2);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = newOrder(customer, fx, heavy, 2, "90210");
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, result.outcome());
        // 提交不扣费：余额原样（PG numeric 读回 scale 不定，按值比较）
        assertEquals(0, new BigDecimal("31.6000").compareTo(customerRepository
                .findByTenantIdAndId(TENANT, customer.getId()).orElseThrow().getBalances().get("USD")));
    }

    // ---------------------------------------------------------------- TC-WP05-002 次品不可选

    @Test
    void tc002_defectiveStockNotSelectableAndNotLockable() {
        WarehouseFixture fx = newWarehouseFixture("W504");
        Customer customer = newCustomer();
        Product defectiveOnly = newProduct(customer, "SKU504-D", "BC504D", "10", "8", "5", "0.5");
        Product normal = newProduct(customer, "SKU504-N", "BC504N", "10", "8", "5", "0.5");
        stockDefective(fx, customer, defectiveOnly, 5);
        stockPositive(fx, customer, normal, 3);
        newCoverage("USPS", "90000", "99999", "70");

        // 选择器：只有次品库存的产品不出现；正品有可用量的出现
        List<OutboundService.SelectableProduct> selectable = outboundService
                .listSelectableProducts(TENANT, customer.getId(), fx.warehouse().getId());
        assertTrue(selectable.stream().noneMatch(s -> s.productId().equals(defectiveOnly.getId())));
        assertTrue(selectable.stream().anyMatch(s -> s.productId().equals(normal.getId())
                && s.availableQty() == 3));

        // 下单次品-only 产品：正品可用为 0 → 先触发截断协议（可用 0 明示），确认后提交被明确拒绝
        OutboundOrder order = newOrder(customer, fx, defectiveOnly, 1, "90210");
        OutboundService.SubmitResult first = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.TRUNCATION_CONFIRMATION_REQUIRED, first.outcome());
        assertEquals(0, first.truncations().get(0).availableQty());
        outboundService.confirmTruncation(TENANT, order.getId(), OMS_OPERATOR);
        BizException ex = assertThrows(BizException.class,
                () -> outboundService.submit(TENANT, order.getId(), OMS_OPERATOR));
        assertEquals(ErrorCode.INSUFFICIENT_STOCK, ex.errorCode());
        // 次品行分毫未动
        Inventory defRow = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), defectiveOnly.getId())
                .stream().filter(r -> r.getQuality() == Inventory.Quality.DEFECTIVE).findFirst().orElseThrow();
        assertEquals(5, defRow.getQtyAvailable());
        assertEquals(0, defRow.getQtyLocked());
    }

    // ---------------------------------------------------------------- 快捷出库与草稿取消

    @Test
    void quickOutbound_skipsWaveButDeductsAtCompletion() {
        WarehouseFixture fx = newWarehouseFixture("W505");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU505-A", "BC505A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 4);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = newOrder(customer, fx, product, 2, "90210");
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        reviewService.inspectOrder(TENANT, order.getId(), OPERATOR);
        outboundService.quickOutbound(TENANT, order.getId(), OPERATOR);
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(2, row.getQtyTotal());
        assertEquals(2, row.getQtyAvailable());
        assertEquals(0, row.getQtyLocked());
        assertEquals(1, feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId()).size());
    }

    @Test
    void cancelDraft_onlyBeforeSubmit() {
        WarehouseFixture fx = newWarehouseFixture("W506");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU506-A", "BC506A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 4);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder draft = newOrder(customer, fx, product, 1, "90210");
        outboundService.cancelDraft(TENANT, draft.getId(), OMS_OPERATOR);
        assertEquals(OutboundOrder.OmsStatus.CANCELLED,
                orderRepository.findByTenantIdAndId(TENANT, draft.getId()).orElseThrow().getOmsStatus());

        OutboundOrder submitted = newOrder(customer, fx, product, 1, "90210");
        outboundService.submit(TENANT, submitted.getId(), OMS_OPERATOR);
        BizException ex = assertThrows(BizException.class,
                () -> outboundService.cancelDraft(TENANT, submitted.getId(), OMS_OPERATOR));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, ex.errorCode());
        assertTrue(ex.getMessage().contains("截单"));
    }
}
