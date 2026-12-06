package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundExceptionService;
import com.fleexspace.outbound.service.OutboundService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分区/称重校验异常落点（规格 §5.2 F1 + §10.1；行为与 TC-WP06-001/002 同口径，本包先行落地）：
 * 校验失败 → OMS 异常单、不锁定、无费用单；异常单改渠道面单必填（TC-WP05-011）；处置后可重提。
 */
class ValidationExceptionTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private OutboundExceptionService exceptionService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;

    private OutboundOrder newOrder(Customer customer, WarehouseFixture fx, Product product, int qty,
                                   String zip, String channel) {
        return outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), channel,
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "IL", "Chicago",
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

    @Test
    void unzonedDestination_landsInOmsException_noLockNoFeeDoc() {
        WarehouseFixture fx = newWarehouseFixture("W541");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU541-A", "BC541A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 4);
        newCoverage("USPS", "90000", "99999", "70");

        // 60601 不在 USPS 分区段内：提交不硬拦成错误，而是直入 OMS 异常（TC-WP06-001 口径）
        OutboundOrder order = newOrder(customer, fx, product, 1, "60601", "USPS");
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.VALIDATION_FAILED_ABNORMAL, result.outcome());

        OutboundOrder abnormal = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.OmsStatus.ABNORMAL, abnormal.getOmsStatus());
        assertEquals(OutboundOrder.WmsStatus.NOT_SYNCED, abnormal.getWmsStatus());
        // 不锁定库存：可用不变
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(4, row.getQtyAvailable());
        assertEquals(0, row.getQtyLocked());
        // 无费用单
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId()).isEmpty());
        // 异常单落点：类型/原因原文/OMS 队列可见
        List<OutboundException> queue = outboundService.omsExceptionQueue(TENANT, customer.getId());
        assertEquals(1, queue.size());
        assertEquals(OutboundException.Type.ZONE_WEIGH_VALIDATION, queue.get(0).getType());
        assertTrue(queue.get(0).getReason().contains("分区称重校验"));
        assertTrue(queue.get(0).getReason().contains("邮编超出物流渠道的分区范围"));
    }

    @Test
    void overweightBeyondChannelBand_landsInException_noLock_f1() {
        WarehouseFixture fx = newWarehouseFixture("W542");
        Customer customer = newCustomer();
        // BIG：1m³、实重 5kg → 体积重 100*100*100/5000 = 200kg，超渠道 70kg 段上限
        Product big = newProduct(customer, "SKU542-BIG", "BC542B", "100", "100", "100", "5");
        stockPositive(fx, customer, big, 2);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = newOrder(customer, fx, big, 1, "90210", "USPS");
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.VALIDATION_FAILED_ABNORMAL, result.outcome());
        // F1 定案：校验失败永不锁定（2/2/0）
        Inventory row = positiveRow(customer, fx, big);
        assertEquals(2, row.getQtyTotal());
        assertEquals(2, row.getQtyAvailable());
        assertEquals(0, row.getQtyLocked());
        List<OutboundException> queue = outboundService.omsExceptionQueue(TENANT, customer.getId());
        assertEquals(1, queue.size());
        assertTrue(queue.get(0).getReason().contains("超出物流渠道重量段上限"));
    }

    @Test
    void tc011_abnormalOrderChangeToUploadLabelRequiresLabelFile_thenDisposeAndResubmit() {
        WarehouseFixture fx = newWarehouseFixture("W543");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU543-A", "BC543A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 4);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = newOrder(customer, fx, product, 1, "60601", "USPS");
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundOrder.OmsStatus.ABNORMAL,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getOmsStatus());

        // 改上传面单渠道未传面单文件：报红拦截
        BizException ex = assertThrows(BizException.class, () -> outboundService.changeChannel(
                TENANT, order.getId(), "CUSTOM", OutboundOrder.ChannelType.UPLOAD_LABEL, null, OMS_OPERATOR));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
        assertTrue(ex.getMessage().contains("面单文件"));
        // 带面单文件可改
        outboundService.changeChannel(TENANT, order.getId(), "CUSTOM",
                OutboundOrder.ChannelType.UPLOAD_LABEL, "labels/order-543.pdf", OMS_OPERATOR);

        // 处置回待提交 → 补上 60601 分区段（改址等价路径）→ 重提成功并锁定
        OutboundException exception = outboundService.omsExceptionQueue(TENANT, customer.getId()).get(0);
        exceptionService.dispose(TENANT, exception.getId(),
                OutboundException.Disposition.RETURN_TO_PENDING, "已改自上传面单并补分区", OMS_OPERATOR);
        newCoverage("CUSTOM", "60601", "60601", "70");
        OutboundService.SubmitResult resubmitted = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, resubmitted.outcome());
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(1, row.getQtyLocked());
    }
}
