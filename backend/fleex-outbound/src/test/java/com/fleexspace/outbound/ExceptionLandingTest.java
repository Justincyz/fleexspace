package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryLock;
import com.fleexspace.inventory.repo.InventoryLockRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.CustomerCreditLimit;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.CustomerCreditLimitRepository;
import com.fleexspace.outbound.domain.InterceptionRequest;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.InterceptionService;
import com.fleexspace.outbound.service.OutboundExceptionService;
import com.fleexspace.outbound.service.OutboundService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 异常落点总则复核（规格 §5.2 F1 / §10.1；用例 TC-WP06-001/002/005/012）：
 * 校验类异常不出仓、不锁库存、落 OMS 异常队列，出清路径（改址重提 / 取消）完整保留；
 * 无报价客户的出库门槛唯一口径 = 可下单金额；异常取消后锁定干净、库存回基线、
 * 同类异常在不同配置下行为一致（防领星竞态复现）。
 */
class ExceptionLandingTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private OutboundExceptionService exceptionService;
    @Autowired
    private InterceptionService interceptionService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryLockRepository lockRepository;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private CustomerCreditLimitRepository creditLimitRepository;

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

    private void assertBaseline(Customer customer, WarehouseFixture fx, Product product,
                                int total, int available, int locked) {
        Inventory row = positiveRow(customer, fx, product);
        assertEquals(total, row.getQtyTotal());
        assertEquals(available, row.getQtyAvailable());
        assertEquals(locked, row.getQtyLocked());
    }

    // ---------------------------------------------------------------- TC-WP06-001 未分区：改址重提 / 取消

    @Test
    void tc001_unzoned_changeAddressAndResubmit_landingPathComplete() {
        WarehouseFixture fx = newWarehouseFixture("W611");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU611-A", "BC611A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 4);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = newOrder(customer, fx, product, 1, "60601", "USPS");
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.VALIDATION_FAILED_ABNORMAL, result.outcome());
        assertBaseline(customer, fx, product, 4, 4, 0);
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId()).isEmpty());

        // 改址（60601 → 90210，落入分区段）→ 异常处置回待提交 → 重提成功并锁定
        outboundService.changeRecipientZip(TENANT, order.getId(), "90210", OMS_OPERATOR);
        OutboundException exception = outboundService.omsExceptionQueue(TENANT, customer.getId()).get(0);
        exceptionService.dispose(TENANT, exception.getId(),
                OutboundException.Disposition.RETURN_TO_PENDING, "客户改址至 90210", OMS_OPERATOR);
        OutboundService.SubmitResult resubmitted = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, resubmitted.outcome());
        assertBaseline(customer, fx, product, 4, 3, 1);
    }

    @Test
    void tc001_unzoned_cancelPath_releasesNothingAndCloses() {
        WarehouseFixture fx = newWarehouseFixture("W612");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU612-A", "BC612A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 4);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = newOrder(customer, fx, product, 1, "60601", "USPS");
        outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        OutboundException exception = outboundService.omsExceptionQueue(TENANT, customer.getId()).get(0);
        exceptionService.dispose(TENANT, exception.getId(),
                OutboundException.Disposition.RELEASE_AND_CANCEL, "客户取消", OMS_OPERATOR);
        OutboundOrder cancelled = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.OmsStatus.CANCELLED, cancelled.getOmsStatus());
        assertTrue(outboundService.omsExceptionQueue(TENANT, customer.getId()).isEmpty());
        assertBaseline(customer, fx, product, 4, 4, 0);
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId()).isEmpty());
    }

    // ---------------------------------------------------------------- TC-WP06-002 F1 三次一致

    @Test
    void tc002_overweightRepeatedThreeTimes_neverLocks_f1Deterministic() {
        WarehouseFixture fx = newWarehouseFixture("W613");
        Customer customer = newCustomer();
        // BIG：体积重 200kg 超渠道 70kg 段上限（同批次 H §TC-H10 场景）
        Product big = newProduct(customer, "SKU613-BIG", "BC613B", "100", "100", "100", "5");
        stockPositive(fx, customer, big, 2);
        newCoverage("USPS", "90000", "99999", "70");

        for (int i = 1; i <= 3; i++) {
            OutboundOrder order = newOrder(customer, fx, big, 1, "90210", "USPS");
            OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
            assertEquals(OutboundService.SubmitOutcome.VALIDATION_FAILED_ABNORMAL, result.outcome(),
                    "第 " + i + " 次行为必须一致");
            // 先校验后锁定：三次均不锁定（2/2/0），无一条 ACTIVE 锁定残留
            assertBaseline(customer, fx, big, 2, 2, 0);
            assertTrue(lockRepository.findByTenantIdAndDocNoAndStatus(
                    TENANT, order.getDocNo(), InventoryLock.Status.ACTIVE).isEmpty());
            assertEquals(i, outboundService.omsExceptionQueue(TENANT, customer.getId()).size());
        }
    }

    // ---------------------------------------------------------------- TC-WP06-012 异常取消后回基线、跨配置一致

    @Test
    void tc012_overweightExceptionCancel_locksClean_consistentAcrossConfigs() {
        WarehouseFixture fx = newWarehouseFixture("W614");
        Customer customer = newCustomer();
        Product big = newProduct(customer, "SKU614-BIG", "BC614B", "100", "100", "100", "5");
        stockPositive(fx, customer, big, 2);
        // 两套不同渠道配置（段上限 70 / 30），同类异常行为必须一致
        newCoverage("USPS", "90000", "99999", "70");
        newCoverage("FEDEX", "90000", "99999", "30");

        for (String channel : List.of("USPS", "FEDEX")) {
            OutboundOrder order = newOrder(customer, fx, big, 1, "90210", channel);
            OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
            assertEquals(OutboundService.SubmitOutcome.VALIDATION_FAILED_ABNORMAL, result.outcome(), channel);
            OutboundException exception = outboundService.omsExceptionQueue(TENANT, customer.getId()).stream()
                    .filter(e -> e.getOutboundOrderId().equals(order.getId())).findFirst().orElseThrow();
            exceptionService.dispose(TENANT, exception.getId(),
                    OutboundException.Disposition.RELEASE_AND_CANCEL, "拦截取消", OMS_OPERATOR);
            // 锁干净释放、库存回基线、无费用单
            assertBaseline(customer, fx, big, 2, 2, 0);
            assertTrue(lockRepository.findByTenantIdAndDocNoAndStatus(
                    TENANT, order.getDocNo(), InventoryLock.Status.ACTIVE).isEmpty(), channel);
            assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                    TENANT, FeeDocument.SourceType.OUTBOUND, order.getId()).isEmpty(), channel);
        }
        assertTrue(outboundService.omsExceptionQueue(TENANT, customer.getId()).isEmpty());
    }

    // ---------------------------------------------------------------- TC-WP06-005 无报价客户门槛与重提

    @Test
    void tc005_noPlanCustomer_gateBlocksThenCreditAllows_cancelClean() {
        WarehouseFixture fx = newWarehouseFixture("W615");
        Customer customer = newCustomer();
        // 无报价方案客户，余额 -0.1200（批次 J10 补验场景）：可下单 <= 0 → 拦截且原因明确
        customer.getBalances().put("USD", new BigDecimal("-0.1200"));
        customerRepository.save(customer);
        Product product = newProduct(customer, "SKU615-A", "BC615A", "10", "8", "5", "0.5");
        stockPositive(fx, customer, product, 3);
        newCoverage("USPS", "90000", "99999", "70");

        OutboundOrder order = newOrder(customer, fx, product, 1, "90210", "USPS");
        BizException ex = assertThrows(BizException.class,
                () -> outboundService.submit(TENANT, order.getId(), OMS_OPERATOR));
        assertEquals(ErrorCode.ORDERABLE_INSUFFICIENT, ex.errorCode());
        assertTrue(ex.getMessage().contains("可下单金额不足"));
        assertBaseline(customer, fx, product, 3, 3, 0);

        // 临时授信 10 → 可下单 = 9.88：无报价本身不拦截，提交成功进仓库处理中
        CustomerCreditLimit credit = new CustomerCreditLimit();
        credit.setTenantId(TENANT);
        credit.setCustomerId(customer.getId());
        credit.setCurrency("USD");
        credit.setLimitAmount(new BigDecimal("10.0000"));
        credit.setCreatedBy(OPERATOR);
        credit.setUpdatedBy(OPERATOR);
        creditLimitRepository.save(credit);
        OutboundService.SubmitResult result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, result.outcome());
        OutboundOrder submitted = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING, submitted.getOmsStatus());
        assertBaseline(customer, fx, product, 3, 2, 1);

        // 取消（波次前截单直接取消）：无费用单、库存回滚至基线
        InterceptionRequest request = interceptionService.requestInterception(
                TENANT, order.getId(), "无报价客户取消验证", OMS_OPERATOR);
        interceptionService.confirmInterception(TENANT, request.getId(), OPERATOR);
        assertEquals(OutboundOrder.OmsStatus.CANCELLED,
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getOmsStatus());
        assertBaseline(customer, fx, product, 3, 3, 0);
        assertTrue(feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceId(
                TENANT, FeeDocument.SourceType.OUTBOUND, order.getId()).isEmpty());
    }
}
