package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundLine;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundLineRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.outbound.service.WaveService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OMS 出库多行建单包（backend/README §69）：领域模型与服务层本已多行（订单-行两级、
 * 逐行锁定/计费），本包钉三件收口——① 多行全链（建单→按行锁定→波次/拣货→复核→
 * 出库完成按行扣减→费用单生成）；② 同单同 SKU 重复行建单拦截（规格/领星证据无条文，
 * 保守口径：拦截并提示合并、不静默合并改数量，待总控裁定）；③ 行数上限 100 行；
 * ④ 提交截断按产品聚合的纵深防御（直造同品多行数据时可用量不被逐行重复计算）。
 */
class MultiLineOutboundTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private WaveService waveService;
    @Autowired
    private ReviewService reviewService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private OutboundLineRepository lineRepository;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private OutboundService.CreateOutboundCommand cmd(Customer customer, WarehouseFixture fx,
                                                      List<OutboundService.LineSpec> lines) {
        return new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null, lines);
    }

    private Inventory positiveRow(Customer customer, WarehouseFixture fx, Product product) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId())
                .stream().filter(r -> r.getQuality() == Inventory.Quality.POSITIVE)
                .findFirst().orElseThrow();
    }

    // ---------------------------------------------------------------- 多行全链

    @Test
    void multiLine_fullChain_locksPerLine_wavePickReview_completeDeductsPerLine() {
        WarehouseFixture fx = newWarehouseFixture("W531");
        Customer customer = newCustomer();
        Product a = newProduct(customer, "SKU531-A", "BC531A", "10", "8", "5", "0.5");
        Product b = newProduct(customer, "SKU531-B", "BC531B", "10", "8", "5", "0.5");
        stockPositive(fx, customer, a, 10);
        stockPositive(fx, customer, b, 10);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = outboundService.createOrder(TENANT, cmd(customer, fx, List.of(
                new OutboundService.LineSpec(a.getId(), 2),
                new OutboundService.LineSpec(b.getId(), 3))),
                customer.getAdminAccount(), OMS_OPERATOR);
        List<OutboundLine> lines = lineRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId());
        assertEquals(2, lines.size());
        assertEquals("SKU531-A", lines.get(0).getSku());
        assertEquals(2, lines.get(0).getRequestedQty());
        assertEquals("SKU531-B", lines.get(1).getSku());
        assertEquals(3, lines.get(1).getRequestedQty());

        // 提交：逐行锁定（A 锁 2、B 锁 3），总量不动
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, result.outcome());
        assertEquals(8, positiveRow(customer, fx, a).getQtyAvailable());
        assertEquals(2, positiveRow(customer, fx, a).getQtyLocked());
        assertEquals(7, positiveRow(customer, fx, b).getQtyAvailable());
        assertEquals(3, positiveRow(customer, fx, b).getQtyLocked());

        // 波次 → 拣货 → 待复核
        var wave = waveService.createManualWave(TENANT, List.of(order.getId()), OPERATOR);
        waveService.completePicking(TENANT, wave.getId(), OPERATOR);
        assertEquals(OutboundOrder.WmsStatus.PENDING_REVIEW,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getWmsStatus());

        // 复核逐件（两产品条码分别扫满各自成单量）
        reviewService.scanItem(TENANT, order.getId(), "BC531A", ReviewService.EntryChannel.SCAN, OPERATOR);
        reviewService.scanItem(TENANT, order.getId(), "BC531A", ReviewService.EntryChannel.SCAN, OPERATOR);
        reviewService.scanItem(TENANT, order.getId(), "BC531B", ReviewService.EntryChannel.SCAN, OPERATOR);
        reviewService.scanItem(TENANT, order.getId(), "BC531B", ReviewService.EntryChannel.SCAN, OPERATOR);
        reviewService.scanItem(TENANT, order.getId(), "BC531B", ReviewService.EntryChannel.SCAN, OPERATOR);

        // 打包 1 包 → 出库完成：按行扣减（A 总量 10→8、B 总量 10→7），费用单同刻生成
        outboundService.pack(TENANT, order.getId(), List.of(new OutboundService.ParcelSpec(
                new BigDecimal("2.5"), new BigDecimal("10"), new BigDecimal("8"),
                new BigDecimal("5"), "TRK531-1")), OPERATOR);
        outboundService.completeOutbound(TENANT, order.getId(), OPERATOR);
        assertEquals(8, positiveRow(customer, fx, a).getQtyTotal());
        assertEquals(0, positiveRow(customer, fx, a).getQtyLocked());
        assertEquals(7, positiveRow(customer, fx, b).getQtyTotal());
        assertEquals(0, positiveRow(customer, fx, b).getQtyLocked());
        OutboundOrder shipped = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.OmsStatus.SHIPPED, shipped.getOmsStatus());
        List<FeeDocument> feeDocs = feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId());
        assertEquals(1, feeDocs.size());
    }

    // ---------------------------------------------------------------- 重复行拦截

    @Test
    void duplicateSkuLines_rejectedAtCreate_withMergeHint_andNothingPersisted() {
        WarehouseFixture fx = newWarehouseFixture("W532");
        Customer customer = newCustomer();
        Product a = newProduct(customer, "SKU532-A", "BC532A", "10", "8", "5", "0.5");
        Product b = newProduct(customer, "SKU532-B", "BC532B", "10", "8", "5", "0.5");

        BizException ex = assertThrows(BizException.class, () -> outboundService.createOrder(
                TENANT, cmd(customer, fx, List.of(
                        new OutboundService.LineSpec(a.getId(), 1),
                        new OutboundService.LineSpec(b.getId(), 1),
                        new OutboundService.LineSpec(a.getId(), 2))),
                customer.getAdminAccount(), OMS_OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("只能出现一行"), ex.getMessage());
        assertTrue(ex.getMessage().contains("合并"), ex.getMessage());
        assertTrue(ex.getMessage().contains("SKU532-A"), ex.getMessage());
        // 整单不落：拦截在落行之前且事务回滚，客户名下无任何出库单
        assertTrue(orderRepository.findByTenantIdAndCustomerId(TENANT, customer.getId()).isEmpty());
    }

    // ---------------------------------------------------------------- 行数上限

    @Test
    void lineLimit_101LinesRejected_100LinesAccepted() {
        WarehouseFixture fx = newWarehouseFixture("W533");
        Customer customer = newCustomer();
        List<OutboundService.LineSpec> lines101 = new ArrayList<>();
        for (int i = 1; i <= 101; i++) {
            Product p = newProduct(customer, "SKU533-" + i, "BC533-" + i, null, null, null, null);
            lines101.add(new OutboundService.LineSpec(p.getId(), 1));
        }
        BizException ex = assertThrows(BizException.class, () -> outboundService.createOrder(
                TENANT, cmd(customer, fx, lines101), customer.getAdminAccount(), OMS_OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("100"), ex.getMessage());
        assertTrue(ex.getMessage().contains("101"), ex.getMessage());

        OutboundOrder order = outboundService.createOrder(
                TENANT, cmd(customer, fx, lines101.subList(0, 100)),
                customer.getAdminAccount(), OMS_OPERATOR);
        assertEquals(100, lineRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId()).size());
    }

    // ---------------------------------------------------------------- 截断聚合防御

    @Test
    void truncation_aggregatesDuplicateProductLines_directBuiltOrder() {
        WarehouseFixture fx = newWarehouseFixture("W534");
        Customer customer = newCustomer();
        Product a = newProduct(customer, "SKU534-A", "BC534A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, a, 15);
        newCoverage("USPS", "90000", "99999", "70");

        // 直造同品两行（绕过建单拦截，模拟存量/其他来源数据）：申请 10 + 10、可用 15
        OutboundOrder order = new OutboundOrder();
        order.setTenantId(TENANT);
        order.setDocNo("OBS-ML-DUP534");
        order.setCustomerId(customer.getId());
        order.setWarehouseId(fx.warehouse().getId());
        order.setChannelCode("USPS");
        order.setChannelType(OutboundOrder.ChannelType.WAREHOUSE_LABEL);
        order.setRecipientZip("90210");
        order.setCurrency("USD");
        order.setOmsStatus(OutboundOrder.OmsStatus.PENDING_SUBMIT);
        order.setWmsStatus(OutboundOrder.WmsStatus.NOT_SYNCED);
        order.setCreatedBy(OMS_OPERATOR);
        order.setUpdatedBy(OMS_OPERATOR);
        order = orderRepository.save(order);
        for (int qty : new int[]{10, 10}) {
            OutboundLine line = new OutboundLine();
            line.setTenantId(TENANT);
            line.setOutboundOrderId(order.getId());
            line.setProductId(a.getId());
            line.setSku(a.getSku());
            line.setRequestedQty(qty);
            line.setConfirmedQty(qty);
            line.setCreatedBy(OMS_OPERATOR);
            line.setUpdatedBy(OMS_OPERATOR);
            lineRepository.save(line);
        }

        // 聚合判定：一笔截断明细（申请合计 20 / 可用 15），不逐行各比 15 而双倍乐观放行
        OutboundService.SubmitResult first = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.TRUNCATION_CONFIRMATION_REQUIRED, first.outcome());
        assertEquals(1, first.truncations().size());
        assertEquals(20, first.truncations().get(0).requestedQty());
        assertEquals(15, first.truncations().get(0).availableQty());
        assertEquals(0, positiveRow(customer, fx, a).getQtyLocked());

        // 确认后按行序分配可用量：行一成单 10、行二成单 5，锁定合计 15
        outboundService.confirmTruncation(TENANT, order.getId(), OMS_OPERATOR);
        OutboundService.SubmitResult done = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, done.outcome());
        List<OutboundLine> lines = lineRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId());
        assertEquals(10, lines.get(0).getConfirmedQty());
        assertEquals(5, lines.get(1).getConfirmedQty());
        assertEquals(15, positiveRow(customer, fx, a).getQtyLocked());
        assertEquals(0, positiveRow(customer, fx, a).getQtyAvailable());
    }
}
