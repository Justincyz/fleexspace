package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.service.BoxInventoryService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.masterdata.domain.BoxType;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.BoxTypeService;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TC-WP02-008 末腿：箱型被引用删除拦截（SPI 生产实现 InboundBoxTypeReferenceChecker）。
 * 引用 = 同客户名下入库箱（InboundBox，条码命中且入库单归属该客户）或箱库存行
 * （BoxInventory，条码命中）；跨客户的同条码留痕不构成引用。拦截口径与控制器
 * 既有承诺一致：400 + VALIDATION_FAILED +「箱型已被入库单引用，不可删除: {条码}」。
 */
@AutoConfigureMockMvc
class BoxTypeReferenceTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "bxref-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    ZoneRepository zoneRepository;
    @Autowired
    LocationRepository locationRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    BoxTypeService boxTypeService;
    @Autowired
    InboundService inboundService;
    @Autowired
    BoxInventoryService boxInventoryService;

    private record Fx(long tenantId, long warehouseId, long locationId,
                      Customer customerA, Customer customerB, Product productA, Product productB) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-BXR-" + n, "箱型引用租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("BXRWH" + n);
        w.setName("箱型引用仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("BXRZP" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zone = zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("BXRKW01");
        loc.setEnabled(true);
        loc = locationRepository.save(loc);
        Customer a = newCustomer(tid, w.getId(), "bxra" + n);
        Customer b = newCustomer(tid, w.getId(), "bxrb" + n);
        Product pa = newProduct(tid, a.getId(), "BXR-SKU-A-" + n);
        Product pb = newProduct(tid, b.getId(), "BXR-SKU-B-" + n);
        return new Fx(tid, w.getId(), loc.getId(), a, b, pa, pb);
    }

    private Customer newCustomer(long tid, long warehouseId, String account) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "箱型引用客户-" + account, "BxRef Co.", "US", account, "BxRef!234567",
                account + "@example.com", "18900000021", true,
                Set.of(warehouseId), account + "@example.com", "18900000021"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private Product newProduct(long tid, long customerId, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        return productRepository.save(p);
    }

    private BoxType newBoxType(Fx fx, Customer customer, String barcode) {
        return boxTypeService.createBoxType(fx.tenantId(), customer.getId(), barcode, "引用测试箱",
                new BigDecimal("40"), new BigDecimal("30"), new BigDecimal("20"),
                new BigDecimal("1.2"), OP);
    }

    private InboundOrder receivableOrder(Fx fx, Customer customer, Product product, String trackingNo) {
        InboundOrder order = inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                customer.getId(), fx.warehouseId(), InboundOrder.ArrivalType.CARTON, trackingNo, null,
                List.of(new InboundService.LineSpec(product.getId(), 10))), OP);
        inboundService.submit(fx.tenantId(), order.getId(), OP);
        inboundService.approve(fx.tenantId(), order.getId(), OP);
        return order;
    }

    @Test
    void referencedByInboundBox_deleteBlocked_serviceAndRest() throws Exception {
        Fx fx = scenario();
        String barcode = "RBX-IN-" + fx.customerA().getId();
        BoxType box = newBoxType(fx, fx.customerA(), barcode);
        InboundOrder order = receivableOrder(fx, fx.customerA(), fx.productA(), "BXR-IN-TRK");
        inboundService.receiveBox(fx.tenantId(), order.getId(), "BXR-MARK-1", fx.productA().getId(),
                5, false, barcode, true, OP);

        // 服务层：VALIDATION_FAILED + 原文
        assertThatThrownBy(() -> boxTypeService.deleteBoxType(fx.tenantId(), box.getId(), OP))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> boxTypeService.deleteBoxType(fx.tenantId(), box.getId(), OP))
                .hasMessage("箱型已被入库单引用，不可删除: " + barcode);

        // REST 层：本客户删 → 400 + 业务码 + 原文；箱型仍在册
        mockMvc.perform(delete("/api/oms/box-types/" + box.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customerA().getId()))
                        .param("account", fx.customerA().getAdminAccount()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("箱型已被入库单引用，不可删除: " + barcode));
        mockMvc.perform(get("/api/oms/box-types")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customerA().getId())))
                .andExpect(jsonPath("$.data", hasSize(1)));

        // 跨客户删被引用箱型 → 仍走范围守卫 404，不泄露存在性
        mockMvc.perform(delete("/api/oms/box-types/" + box.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("customerId", String.valueOf(fx.customerB().getId()))
                        .param("account", fx.customerB().getAdminAccount()))
                .andExpect(status().isNotFound());
    }

    @Test
    void referencedByBoxInventory_deleteBlocked() {
        Fx fx = scenario();
        String barcode = "RBX-STK-" + fx.customerA().getId();
        BoxType box = newBoxType(fx, fx.customerA(), barcode);
        boxInventoryService.putawayBox(fx.tenantId(), new BoxInventoryService.PutawayBoxCommand(
                fx.customerA().getId(), fx.warehouseId(), fx.productA().getId(), fx.locationId(),
                barcode, 2, 5, "BXR-DOC-1"), OP);

        assertThatThrownBy(() -> boxTypeService.deleteBoxType(fx.tenantId(), box.getId(), OP))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> boxTypeService.deleteBoxType(fx.tenantId(), box.getId(), OP))
                .hasMessage("箱型已被入库单引用，不可删除: " + barcode);
        assertThat(boxTypeService.listByCustomer(fx.tenantId(), fx.customerA().getId())).hasSize(1);
    }

    @Test
    void otherCustomerReference_doesNotBlock() {
        Fx fx = scenario();
        // 条码仅在客户内唯一：客户乙的入库箱用了与客户甲箱型相同的条码字符串，
        // 不构成对客户甲箱型的引用（引用判定按客户归属隔离）。
        String barcode = "RBX-X-" + fx.customerA().getId();
        BoxType box = newBoxType(fx, fx.customerA(), barcode);
        InboundOrder orderB = receivableOrder(fx, fx.customerB(), fx.productB(), "BXR-X-TRK");
        inboundService.receiveBox(fx.tenantId(), orderB.getId(), "BXR-MARK-X", fx.productB().getId(),
                5, false, barcode, true, OP);

        boxTypeService.deleteBoxType(fx.tenantId(), box.getId(), OP);
        assertThat(boxTypeService.listByCustomer(fx.tenantId(), fx.customerA().getId())).isEmpty();
    }
}
