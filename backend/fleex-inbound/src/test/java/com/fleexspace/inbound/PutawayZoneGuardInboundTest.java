package com.fleexspace.inbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.service.BoxInventoryService;
import com.fleexspace.inbound.service.DispositionStateService;
import com.fleexspace.inbound.service.ExceptionParcelService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D-23-01 入口侧验证（QA 第 23 轮探针路径）：质量↔库区守卫在内核收口后，
 * 退件处置 / 入库上架 / 箱库存入账三条入口同受约束；异常件转次品（已有服务层
 * 次品区校验）不被误伤。被拦时单据状态与账本均不推进，随后改用匹配库位可正常完成。
 */
class PutawayZoneGuardInboundTest extends AbstractInboundTest {

    @Autowired
    private ReturnService returnService;
    @Autowired
    private DispositionStateService dispositionStateService;
    @Autowired
    private InboundService inboundService;

    /** D0010 数据化口径：次品上架以运营自定义状态承接（PUTAWAY_DEFECTIVE 动作）。 */
    private String defectiveStockState() {
        return dispositionStateService.list(TENANT).stream()
                .filter(s -> s.getCode().equals("DEFECTIVE_STOCK")).findFirst()
                .orElseGet(() -> dispositionStateService.create(TENANT, "DEFECTIVE_STOCK", "次品入库",
                        DispositionState.ActionType.PUTAWAY_DEFECTIVE, DispositionState.TargetPart.DEFECTIVE,
                        null, false, 10, OPERATOR)).getCode();
    }
    @Autowired
    private PutawayService putawayService;
    @Autowired
    private BoxInventoryService boxInventoryService;
    @Autowired
    private ExceptionParcelService exceptionService;
    @Autowired
    private ReturnLineRepository returnLineRepository;
    @Autowired
    private InboundLineRepository inboundLineRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

    private int inventoryTotal(Customer customer, WarehouseFixture fx, Product product,
                               Inventory.Quality quality) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(TENANT, customer.getId(),
                        fx.warehouse().getId(), product.getId()).stream()
                .filter(r -> r.getQuality() == quality)
                .mapToInt(Inventory::getQtyTotal).sum();
    }

    private ReturnOrder countedReturn(WarehouseFixture fx, Customer customer, Product product,
                                      String trackingNo) {
        ReturnOrder order = returnService.createReturn(TENANT, new ReturnService.CreateReturnCommand(
                ReturnOrder.Type.BUYER, customer.getId(), fx.warehouse().getId(), trackingNo, null, false,
                List.of(new ReturnService.LineSpec(product.getId(), 3))), OMS_OPERATOR);
        returnService.registerArrival(TENANT, order.getId(), OPERATOR);
        Long line = returnLineRepository.findByTenantIdAndReturnOrderId(TENANT, order.getId()).get(0).getId();
        returnService.count(TENANT, order.getId(), line, 2, 1, OPERATOR);
        returnService.closeCounting(TENANT, order.getId(), true, OPERATOR);
        return order;
    }

    private Long returnLineId(Long returnId) {
        return returnLineRepository.findByTenantIdAndReturnOrderId(TENANT, returnId).get(0).getId();
    }

    // ------------------------------------------------ D-23-01 探针路径：退件正品处置入次品区

    @Test
    void returnGoodPartIntoDefectiveLocation_blocked_thenSucceedsWithPositiveLocation() {
        WarehouseFixture fx = newWarehouseFixture("W471");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU471-1");
        ReturnOrder order = countedReturn(fx, customer, product, "RTK471");
        Long line = returnLineId(order.getId());

        BizException ex = assertThrows(BizException.class, () -> returnService.processGoodPart(
                TENANT, order.getId(), line, fx.defectiveLocation().getId(), OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("正品"), "文案须明示质量与库区: " + ex.getMessage());
        // 被拦不推进：正品未入账、正品部分未标处置、暂存量不变
        assertEquals(0, inventoryTotal(customer, fx, product, Inventory.Quality.POSITIVE));
        assertEquals(3, returnService.stagingQty(TENANT, order.getId()));

        returnService.processGoodPart(TENANT, order.getId(), line, fx.positiveLocation().getId(), OPERATOR);
        assertEquals(2, inventoryTotal(customer, fx, product, Inventory.Quality.POSITIVE));
    }

    @Test
    void returnDefectivePartIntoPositiveLocation_blocked_thenSucceedsWithDefectiveLocation() {
        WarehouseFixture fx = newWarehouseFixture("W472");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU472-1");
        ReturnOrder order = countedReturn(fx, customer, product, "RTK472");
        Long line = returnLineId(order.getId());

        BizException ex = assertThrows(BizException.class, () -> returnService.processDefectivePart(
                TENANT, order.getId(), line, defectiveStockState(),
                fx.positiveLocation().getId(), null, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertEquals(0, inventoryTotal(customer, fx, product, Inventory.Quality.DEFECTIVE));
        assertEquals(3, returnService.stagingQty(TENANT, order.getId()));

        returnService.processDefectivePart(TENANT, order.getId(), line,
                defectiveStockState(), fx.defectiveLocation().getId(), null, OPERATOR);
        assertEquals(1, inventoryTotal(customer, fx, product, Inventory.Quality.DEFECTIVE));
    }

    // ------------------------------------------------ 入库上架入口

    @Test
    void inboundPutawayLineIntoDefectiveLocation_blocked_thenSucceedsWithPositiveLocation() {
        WarehouseFixture fx = newWarehouseFixture("W473");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU473-1");
        InboundOrder order = inboundService.createOrder(TENANT, new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouse().getId(), InboundOrder.ArrivalType.EXPRESS_PARCEL,
                "TRK473", fx.virtualLocation().getId(),
                List.of(new InboundService.LineSpec(product.getId(), 2))), OMS_OPERATOR);
        inboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        inboundService.approve(TENANT, order.getId(), OPERATOR);
        Long line = inboundLineRepository.findByTenantIdAndInboundOrderId(TENANT, order.getId()).get(0).getId();
        inboundService.receive(TENANT, new InboundService.ReceiveCommand(order.getId(),
                List.of(new InboundService.ReceiveLine(line, 2)), false), OPERATOR);
        inboundService.finishReceiving(TENANT, order.getId(), OPERATOR);

        var putaway = putawayService.listPutawayOrders(TENANT, order.getId()).get(0);
        var paLine = putawayService.listLines(TENANT, putaway.getId()).get(0);
        BizException ex = assertThrows(BizException.class, () -> putawayService.completeLine(
                TENANT, putaway.getId(), paLine.getId(), fx.defectiveLocation().getId(), 2, OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertEquals(0, inventoryTotal(customer, fx, product, Inventory.Quality.POSITIVE));
        assertEquals(0, putawayService.listLines(TENANT, putaway.getId()).get(0).getDoneQty(),
                "被拦不得推进上架行");

        putawayService.completeLine(TENANT, putaway.getId(), paLine.getId(),
                fx.positiveLocation().getId(), 2, OPERATOR);
        assertEquals(2, inventoryTotal(customer, fx, product, Inventory.Quality.POSITIVE));
    }

    // ------------------------------------------------ 箱库存入账入口（正品口径）

    @Test
    void boxPutawayIntoDefectiveLocation_blocked_convertPathUnaffected() {
        WarehouseFixture fx = newWarehouseFixture("W474");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU474-1");

        BizException ex = assertThrows(BizException.class, () -> boxInventoryService.putawayBox(
                TENANT, new BoxInventoryService.PutawayBoxCommand(customer.getId(), fx.warehouse().getId(),
                        product.getId(), fx.defectiveLocation().getId(), "BOX474", 1, 6, "PB-474"),
                OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());

        var box = boxInventoryService.putawayBox(TENANT, new BoxInventoryService.PutawayBoxCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.positiveLocation().getId(),
                "BOX474", 1, 6, "PB-474"), OPERATOR);
        boxInventoryService.convertToProducts(TENANT, box.getId(), 1, OPERATOR);
        assertEquals(6, inventoryTotal(customer, fx, product, Inventory.Quality.POSITIVE),
                "拆箱转产品仍走内核入账（同库位正品区，不误伤）");
    }

    // ------------------------------------------------ 盘点 A5：按箱上架库位归属

    @Test
    void boxPutawayIntoOtherWarehouseLocation_blocked() {
        WarehouseFixture fx = newWarehouseFixture("W476");
        WarehouseFixture other = newWarehouseFixture("W477");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU476-1");

        BizException ex = assertThrows(BizException.class, () -> boxInventoryService.putawayBox(
                TENANT, new BoxInventoryService.PutawayBoxCommand(customer.getId(), fx.warehouse().getId(),
                        product.getId(), other.positiveLocation().getId(), "BOX476", 1, 6, "PB-476"),
                OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("库位不属于该仓库"),
                "文案须明示归属: " + ex.getMessage());
        assertEquals(0, boxInventoryService.listAvailable(
                TENANT, customer.getId(), fx.warehouse().getId(), product.getId()).size(),
                "被拦不得落箱库存行");
    }

    // ------------------------------------------------ 异常件转次品不误伤

    @Test
    void exceptionParcelToDefective_stillBooked() {
        WarehouseFixture fx = newWarehouseFixture("W475");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU475-1");
        ExceptionParcel parcel = exceptionService.register(TENANT, new ExceptionParcelService.RegisterCommand(
                fx.warehouse().getId(), ExceptionParcel.Type.DAMAGED, "T-475",
                customer.getId(), product.getId(), 2, fx.positiveLocation().getId(), null, "外箱破损"), OPERATOR);

        ExceptionParcel closed = exceptionService.confirmDisposition(TENANT, parcel.getId(),
                "EXC_TO_DEFECTIVE", fx.defectiveLocation().getId(), null, "转次品", OPERATOR);
        assertEquals("EXC_TO_DEFECTIVE", closed.getDispositionCode());
        assertEquals(2, inventoryTotal(customer, fx, product, Inventory.Quality.DEFECTIVE),
                "异常件转次品入账不受内核守卫误伤（服务层既有次品区校验先行）");
    }
}
