package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.BoxInventory;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.repo.BoxInventoryRepository;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.service.BoxInventoryService;
import com.fleexspace.inbound.service.InboundQueryService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.InboundSettingsService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-04 上架侧用例：TC-WP04-003（部分上架）/ 005（分箱收货）/ 008（费用单生成时点）/ 016（箱库存）。
 */
class PutawayChainTest extends AbstractInboundTest {

    @Autowired
    private InboundService inboundService;
    @Autowired
    private PutawayService putawayService;
    @Autowired
    private InboundQueryService queryService;
    @Autowired
    private BoxInventoryService boxInventoryService;
    @Autowired
    private InboundSettingsService settingsService;
    @Autowired
    private BoxInventoryRepository boxInventoryRepository;
    @Autowired
    private InboundOrderRepository orderRepository;
    @Autowired
    private InboundLineRepository lineRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

    private InboundOrder receivedOrder(WarehouseFixture fx, Customer customer, Product product,
                                       int forecastQty, int receiveQty, String trackingNo) {
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                trackingNo, fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), forecastQty))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        Long line = lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId()).get(0).getId();
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(order.getId(),
                List.of(new InboundService.ReceiveLine(line, receiveQty)), false), OPERATOR);
        return inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);
    }

    private List<FeeDocument> feeDocsOf(Long inboundOrderId) {
        return feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.INBOUND, inboundOrderId);
    }

    // ---------------------------------------------------------------- TC-WP04-003 部分上架

    @Test
    void tc003_partialPutawayHasPhysicalLandingAndBillsOnceAtFullCompletion() {
        WarehouseFixture fx = newWarehouseFixture("W413");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU413-1");
        InboundOrder order = receivedOrder(fx, customer, product, 4, 4, "TRK413");

        var putaway = putawayService.listPutawayOrders(TENANT, order.getId()).get(0);
        var paLine = putawayService.listLines(TENANT, putaway.getId()).get(0);

        // 先上架 2 件：库存入账 2；未上架 2 件有落点（收货暂存库位）+ 队列（未完成上架行）
        putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(), fx.positiveLocation().getId(), 2, OPERATOR);
        assertEquals(2, inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(TENANT, customer.getId(),
                        fx.warehouse().getId(), product.getId()).stream()
                .mapToInt(Inventory::getQtyTotal).sum());
        // S3-2 补断言（QA 第 5 轮）：批次号 = 仓库时区（America/Los_Angeles）的上架完成日，
        // 不得取服务器/UTC 日期——跨时区日期边界时两者可差一天，此断言钉死取值来源。
        LocalDate warehouseToday = LocalDate.now(ZoneId.of(fx.warehouse().getTimezone()));
        inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(TENANT, customer.getId(),
                        fx.warehouse().getId(), product.getId())
                .forEach(row -> assertEquals(warehouseToday, row.getBatchNo(),
                        "批次号须为仓库时区上架完成日"));
        InboundOrder mid = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(InboundOrder.Status.PUTAWAY_IN_PROGRESS, mid.getStatus());
        assertEquals(fx.virtualLocation().getId(), mid.getStagingLocationId(), "未上架件的物理落点=收货暂存库位");
        var pendingLine = putawayService.listLines(TENANT, putaway.getId()).get(0);
        assertEquals(2, pendingLine.getPlannedQty() - pendingLine.getDoneQty(), "剩余 2 件必须留在待上架队列中可见");
        // 在途口径（规格 §6.1）：已收货未上架 = 2
        assertEquals(2, queryService.inTransitQty(TENANT, customer.getId(), fx.warehouse().getId(), product.getId()));
        // 部分上架不计费
        assertEquals(0, feeDocsOf(order.getId()).size());

        // 补上架 2 件：整单完成，费用按整单 4×0.5=2.0000 一次生成
        putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(), fx.positiveLocation().getId(), 2, OPERATOR);
        assertEquals(InboundOrder.Status.COMPLETED,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus());
        List<FeeDocument> docs = feeDocsOf(order.getId());
        assertEquals(1, docs.size());
        assertEquals(0, new BigDecimal("2.0000").compareTo(docs.get(0).getTotalAmount()));
        assertEquals(0, queryService.inTransitQty(TENANT, customer.getId(), fx.warehouse().getId(), product.getId()));
    }

    // ---------------------------------------------------------------- TC-WP04-005 分箱收货

    @Test
    void tc005_boxedReceivingCreatesOnePutawayPerBoxAndStatusIsSingleSource() {
        WarehouseFixture fx = newWarehouseFixture("W415");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU415-1");
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK415", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), 20))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        inboundService.receiveBox(TENANT, order.getId(), "BOX415-A", product.getId(), 10, false, OPERATOR);
        inboundService.receiveBox(TENANT, order.getId(), "BOX415-B", product.getId(), 10, false, OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);

        List<PutawayOrder> putaways = putawayService.listPutawayOrders(TENANT, order.getId());
        assertEquals(2, putaways.size(), "分箱收货：一箱一张上架单");

        // 完成第一箱：OMS 视图与 WMS 真实状态同源（同一状态字段秒级一致，不存在滞后副本）
        PutawayOrder first = putaways.get(0);
        var firstLine = putawayService.listLines(TENANT, first.getId()).get(0);
        putawayService.completeLine(TENANT, first.getId(), firstLine.getId(), fx.positiveLocation().getId(), 10, OPERATOR);
        assertEquals(InboundOrder.Status.PUTAWAY_IN_PROGRESS, queryService.statusOf(TENANT, order.getId()));
        assertEquals(queryService.statusOf(TENANT, order.getId()),
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus());

        PutawayOrder second = putaways.get(1);
        var secondLine = putawayService.listLines(TENANT, second.getId()).get(0);
        putawayService.completeLine(TENANT, second.getId(), secondLine.getId(), fx.positiveLocation().getId(), 10, OPERATOR);
        assertEquals(InboundOrder.Status.COMPLETED, queryService.statusOf(TENANT, order.getId()));
    }

    // ---------------------------------------------------------------- TC-WP04-008 费用单生成时点

    @Test
    void tc008_feeDocumentGeneratedExactlyOnceAtPutawayCompletion() {
        WarehouseFixture fx = newWarehouseFixture("W418");
        Customer customer = newCustomer();
        Product heavy = newProduct(customer, "SKU418-HEAVY");
        InboundOrder order = receivedOrder(fx, customer, heavy, 1, 1, "TRK418");

        // 上架完成前：无费用单
        assertEquals(0, feeDocsOf(order.getId()).size());

        var putaway = putawayService.listPutawayOrders(TENANT, order.getId()).get(0);
        var paLine = putawayService.listLines(TENANT, putaway.getId()).get(0);
        putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(), fx.positiveLocation().getId(), 1, OPERATOR);

        // 上架完成即生成 1 条：HEAVY×1 入库操作费 = 0.5000（占位费率口径，金额引擎归 WP-07）
        List<FeeDocument> docs = feeDocsOf(order.getId());
        assertEquals(1, docs.size());
        FeeDocument doc = docs.get(0);
        assertTrue(doc.getDocNo().startsWith("TR#"));
        assertEquals(FeeDocument.Status.UNBILLED, doc.getStatus());
        assertEquals(0, new BigDecimal("0.5000").compareTo(doc.getTotalAmount()));
        assertEquals(1, doc.getLines().size());
        assertEquals(0, new BigDecimal("0.5000").compareTo(doc.getLines().get(0).getAmount()));

        // 幂等：重复触发完成路径不得再生成第二条
        putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(), fx.positiveLocation().getId(), 0, OPERATOR);
        assertEquals(1, feeDocsOf(order.getId()).size());
    }

    // ---------------------------------------------------------------- TC-WP04-016 箱库存

    @Test
    void tc016_boxPutawayGeneratesQueryableBoxInventoryAndConvertsToProducts() {
        WarehouseFixture fx = newWarehouseFixture("W416");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU416-1");
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK416", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), 20))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        // 一箱 20 件，自定义箱条码 CUST-BOX-416（箱唛 BOX416-1）
        inboundService.receiveBox(TENANT, order.getId(), "BOX416-1", product.getId(), 20, false,
                "CUST-BOX-416", true, OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);

        var putaway = putawayService.listPutawayOrders(TENANT, order.getId()).get(0);
        var paLine = putawayService.listLines(TENANT, putaway.getId()).get(0);
        assertTrue(paLine.isAsBox(), "按箱上架行须带箱标记");
        putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(), fx.positiveLocation().getId(), 20, OPERATOR);

        // 箱库存真实产生且可查：1 箱 × 20 件/箱，条码为自定义箱条码
        List<BoxInventory> boxes = boxInventoryService.listAvailable(TENANT, customer.getId(),
                fx.warehouse().getId(), product.getId());
        assertEquals(1, boxes.size());
        BoxInventory box = boxes.get(0);
        assertEquals("CUST-BOX-416", box.getBoxBarcode());
        assertEquals(1, box.getQtyBoxes());
        assertEquals(20, box.getQtyPerBox());
        // 按箱上架不直接产生件库存
        assertEquals(0, inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(TENANT, customer.getId(),
                        fx.warehouse().getId(), product.getId()).stream()
                .mapToInt(Inventory::getQtyTotal).sum());

        // 箱 → 产品转换：拆 1 箱 → 件库存 +20，箱库存清零
        boxInventoryService.convertToProducts(TENANT, box.getId(), 1, OPERATOR);
        assertEquals(20, inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(TENANT, customer.getId(),
                        fx.warehouse().getId(), product.getId()).stream()
                .mapToInt(Inventory::getQtyTotal).sum());
        assertEquals(0, boxInventoryService.listAvailable(TENANT, customer.getId(),
                fx.warehouse().getId(), product.getId()).stream().mapToInt(BoxInventory::getQtyBoxes).sum());
    }

    // ---------------------------------------------------------------- S3-1 回归（QA 第 5 轮条件）

    /**
     * S3-1：超收行已全量上架 + 同单另一行未上架完（整单 PUTAWAY_IN_PROGRESS）时，
     * 超收行的「已预报未收货」分量必须钳制为 0——旧公式 (预报−实收) 给出 −2，
     * 会把该产品在途算成负数（规格 §6.1：在途逐行贡献不得为负）。
     */
    @Test
    void s3_1_overReceivedFullyPutawayLineContributesZeroInTransit() {
        WarehouseFixture fx = newWarehouseFixture("W419");
        Customer customer = newCustomer();
        Product over = newProduct(customer, "SKU419-OVER");
        Product pending = newProduct(customer, "SKU419-PEND");
        settingsService.setAllowOverReceipt(TENANT, fx.warehouse().getId(), true, OPERATOR);

        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK419", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(over.getId(), 2),
                        new InboundService.LineSpec(pending.getId(), 3))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        var orderLines = lineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId());
        Long overLineId = orderLines.stream().filter(l -> l.getProductId().equals(over.getId()))
                .findFirst().orElseThrow().getId();
        Long pendLineId = orderLines.stream().filter(l -> l.getProductId().equals(pending.getId()))
                .findFirst().orElseThrow().getId();
        // 超收行：预报 2、实收 4（开关开 + 二次确认）；另一行：预报 3、实收 3
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(order.getId(),
                List.of(new InboundService.ReceiveLine(overLineId, 4),
                        new InboundService.ReceiveLine(pendLineId, 3)), true), OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);

        var putaway = putawayService.listPutawayOrders(TENANT, order.getId()).get(0);
        var paLines = putawayService.listLines(TENANT, putaway.getId());
        var paOver = paLines.stream().filter(l -> l.getProductId().equals(over.getId()))
                .findFirst().orElseThrow();
        var paPend = paLines.stream().filter(l -> l.getProductId().equals(pending.getId()))
                .findFirst().orElseThrow();
        // 超收行全量上架 4；另一行只上架 1（余 2 未上架）→ 整单仍在上架中
        putawayService.completeLine(TENANT, putaway.getId(), paOver.getId(),
                fx.positiveLocation().getId(), 4, OPERATOR);
        putawayService.completeLine(TENANT, putaway.getId(), paPend.getId(),
                fx.positiveLocation().getId(), 1, OPERATOR);
        assertEquals(InboundOrder.Status.PUTAWAY_IN_PROGRESS,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getStatus());

        // 超收行在途贡献 = max(0, 2−4) + (4−4) = 0，不得为 −2
        assertEquals(0, queryService.inTransitQty(TENANT, customer.getId(),
                fx.warehouse().getId(), over.getId()));
        // 未上架行口径不被抵消：已收货未上架 = 3 − 1 = 2
        assertEquals(2, queryService.inTransitQty(TENANT, customer.getId(),
                fx.warehouse().getId(), pending.getId()));
    }

    // ---------------------------------------------------------------- Infra 异议② 箱库存粒度防重

    /**
     * Infra 异议②（总控口径：同粒度至多一行）：同粒度（客户×仓×产品×库位×批次×箱条码）
     * 重复写入须并入既有行、不产生第二行；粒度不同则独立成行；同粒度每箱件数冲突须拒绝。
     */
    @Test
    void infra02_boxPutawaySameGrainMergesIntoSingleRow() {
        WarehouseFixture fx = newWarehouseFixture("W420");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU420-1");

        BoxInventory first = boxInventoryService.putawayBox(TENANT, new BoxInventoryService.PutawayBoxCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.positiveLocation().getId(),
                "BOX420-DUP", 1, 10, "PAS420"), OPERATOR);
        BoxInventory merged = boxInventoryService.putawayBox(TENANT, new BoxInventoryService.PutawayBoxCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.positiveLocation().getId(),
                "BOX420-DUP", 2, 10, "PAS420"), OPERATOR);
        assertEquals(first.getId(), merged.getId(), "同粒度重复写入必须并入既有行");
        assertEquals(3, merged.getQtyBoxes(), "并入后箱数累加 1+2");
        assertEquals(1, boxInventoryRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                TENANT, customer.getId(), fx.warehouse().getId(), product.getId()).size(),
                "同粒度不得产生第二行");

        // 粒度不同（箱条码不同）→ 独立行
        boxInventoryService.putawayBox(TENANT, new BoxInventoryService.PutawayBoxCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.positiveLocation().getId(),
                "BOX420-OTHER", 1, 10, "PAS420"), OPERATOR);
        assertEquals(2, boxInventoryRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                TENANT, customer.getId(), fx.warehouse().getId(), product.getId()).size());

        // 同粒度但每箱件数不一致 → 拒绝（防重不得掩盖口径冲突）
        BizException ex = assertThrows(BizException.class, () -> boxInventoryService.putawayBox(TENANT,
                new BoxInventoryService.PutawayBoxCommand(customer.getId(), fx.warehouse().getId(),
                        product.getId(), fx.positiveLocation().getId(), "BOX420-DUP", 1, 12, "PAS420"),
                OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
    }
}
