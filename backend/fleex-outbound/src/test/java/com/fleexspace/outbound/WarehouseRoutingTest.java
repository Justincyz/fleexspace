package com.fleexspace.outbound;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundExceptionRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.outbound.service.WarehouseRoutingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D0018 / 规格 §5.9 多仓选仓第一阶段：配置化选仓（有货仓集合 → 承运商 zone
 * 比较 → 同 zone 优先级），选仓在锁定之前、结果落出库单留痕；
 * 无有货仓 / 无 zone 数据落异常单（异常必有落点），不锁库存。
 */
class WarehouseRoutingTest extends AbstractOutboundTest {

    @Autowired
    private OutboundService outboundService;
    @Autowired
    private WarehouseRoutingService routingService;
    @Autowired
    private OutboundOrderRepository orderRepository;
    @Autowired
    private OutboundExceptionRepository exceptionRepository;
    @Autowired
    private InventoryRepository inventoryRepository;

    private OutboundOrder newOrder(Customer customer, WarehouseFixture fx, Product product, int qty) {
        return outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), fx.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Tom", "US", "CA", "Los Angeles",
                "1 Main St", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), qty))),
                customer.getAdminAccount(), OMS_OPERATOR);
    }

    private void enableRouting(Customer customer, List<Long> priorities) {
        routingService.saveConfig(TENANT, customer.getId(),
                new WarehouseRoutingService.ConfigCommand(true, "USPS", priorities), OPERATOR);
    }

    private void zone(WarehouseFixture fx, int zone) {
        routingService.upsertZone(TENANT, new WarehouseRoutingService.ZoneCommand(
                fx.warehouse().getId(), "USPS", "90000", "99999", zone), OPERATOR);
    }

    private int lockedQty(Customer customer, WarehouseFixture fx, Product product) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        TENANT, customer.getId(), fx.warehouse().getId(), product.getId())
                .stream().filter(r -> r.getQuality() == Inventory.Quality.POSITIVE)
                .mapToInt(Inventory::getQtyLocked).sum();
    }

    @Test
    void smallerZoneWins_overPriority_andLocksAtChosenWarehouse() {
        WarehouseFixture east = newWarehouseFixture("WRT1E");
        WarehouseFixture west = newWarehouseFixture("WRT1W");
        Customer customer = newCustomer();
        customer.setUsableWarehouseIds(Set.of(east.warehouse().getId(), west.warehouse().getId()));
        customerRepository.save(customer);
        Product product = newProduct(customer, "SKU-RT1", "BCRT1", "10", "8", "5", "0.5");
        stockPositive(east, customer, product, 10);
        stockPositive(west, customer, product, 10);
        newCoverage("USPS", "90000", "99999", "70");
        // 优先级东仓在前，但西仓 zone 更小 → 选西仓
        enableRouting(customer, List.of(east.warehouse().getId(), west.warehouse().getId()));
        zone(east, 7);
        zone(west, 2);

        OutboundOrder order = newOrder(customer, east, product, 2);
        var result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED, result.outcome());
        OutboundOrder submitted = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(west.warehouse().getId(), submitted.getWarehouseId());
        assertEquals("USPS", submitted.getRoutingCarrier());
        assertEquals(2, submitted.getRoutingZone());
        assertTrue(submitted.getRoutingTrace().contains("zone=7"), submitted.getRoutingTrace());
        assertTrue(submitted.getRoutingTrace().contains("zone=2"), submitted.getRoutingTrace());
        assertEquals(2, lockedQty(customer, west, product));
        assertEquals(0, lockedQty(customer, east, product));
    }

    @Test
    void sameZone_priorityDecides() {
        WarehouseFixture a = newWarehouseFixture("WRT2A");
        WarehouseFixture b = newWarehouseFixture("WRT2B");
        Customer customer = newCustomer();
        customer.setUsableWarehouseIds(Set.of(a.warehouse().getId(), b.warehouse().getId()));
        customerRepository.save(customer);
        Product product = newProduct(customer, "SKU-RT2", "BCRT2", "10", "8", "5", "0.5");
        stockPositive(a, customer, product, 5);
        stockPositive(b, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");
        enableRouting(customer, List.of(b.warehouse().getId(), a.warehouse().getId()));
        zone(a, 3);
        zone(b, 3);

        OutboundOrder order = newOrder(customer, a, product, 1);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED,
                outboundService.submit(TENANT, order.getId(), OMS_OPERATOR).outcome());
        assertEquals(b.warehouse().getId(),
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getWarehouseId());
    }

    @Test
    void noWarehouseWithStock_landsRoutingException_noLock() {
        WarehouseFixture a = newWarehouseFixture("WRT3A");
        Customer customer = newCustomer();
        customer.setUsableWarehouseIds(Set.of(a.warehouse().getId()));
        customerRepository.save(customer);
        Product product = newProduct(customer, "SKU-RT3", "BCRT3", "10", "8", "5", "0.5");
        stockPositive(a, customer, product, 1);
        newCoverage("USPS", "90000", "99999", "70");
        enableRouting(customer, List.of(a.warehouse().getId()));
        zone(a, 2);

        OutboundOrder order = newOrder(customer, a, product, 5);
        var result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.ROUTING_FAILED_ABNORMAL, result.outcome());
        OutboundOrder after = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(OutboundOrder.OmsStatus.ABNORMAL, after.getOmsStatus());
        var exceptions = exceptionRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId());
        assertEquals(1, exceptions.size());
        assertEquals(OutboundException.Type.ROUTING_FAILED, exceptions.get(0).getType());
        assertTrue(exceptions.get(0).getReason().contains("无有货仓"), exceptions.get(0).getReason());
        assertEquals(0, lockedQty(customer, a, product));
    }

    @Test
    void stockButNoZoneData_landsRoutingException() {
        WarehouseFixture a = newWarehouseFixture("WRT4A");
        Customer customer = newCustomer();
        customer.setUsableWarehouseIds(Set.of(a.warehouse().getId()));
        customerRepository.save(customer);
        Product product = newProduct(customer, "SKU-RT4", "BCRT4", "10", "8", "5", "0.5");
        stockPositive(a, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");
        enableRouting(customer, List.of(a.warehouse().getId()));
        // 不维护 zone 数据

        OutboundOrder order = newOrder(customer, a, product, 1);
        var result = outboundService.submit(TENANT, order.getId(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.ROUTING_FAILED_ABNORMAL, result.outcome());
        var exceptions = exceptionRepository.findByTenantIdAndOutboundOrderId(TENANT, order.getId());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).getReason().contains("zone"), exceptions.get(0).getReason());
        assertEquals(0, lockedQty(customer, a, product));
    }

    @Test
    void routingDisabled_fallsBackToSpecifiedWarehouse() {
        WarehouseFixture a = newWarehouseFixture("WRT5A");
        WarehouseFixture b = newWarehouseFixture("WRT5B");
        Customer customer = newCustomer();
        customer.setUsableWarehouseIds(Set.of(a.warehouse().getId(), b.warehouse().getId()));
        customerRepository.save(customer);
        Product product = newProduct(customer, "SKU-RT5", "BCRT5", "10", "8", "5", "0.5");
        stockPositive(a, customer, product, 5);
        stockPositive(b, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");
        routingService.saveConfig(TENANT, customer.getId(),
                new WarehouseRoutingService.ConfigCommand(false, "USPS",
                        List.of(b.warehouse().getId())), OPERATOR);
        zone(a, 8);
        zone(b, 2);

        OutboundOrder order = newOrder(customer, a, product, 1);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED,
                outboundService.submit(TENANT, order.getId(), OMS_OPERATOR).outcome());
        assertEquals(a.warehouse().getId(),
                orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow().getWarehouseId());
    }

    @Test
    void nonUsOrder_skipsRouting_keepsSpecifiedWarehouse() {
        // Justin 2026-12-15：第一阶段只做美国，非美国订单不进选仓逻辑
        WarehouseFixture a = newWarehouseFixture("WRT7A");
        WarehouseFixture b = newWarehouseFixture("WRT7B");
        Customer customer = newCustomer();
        customer.setUsableWarehouseIds(Set.of(a.warehouse().getId(), b.warehouse().getId()));
        customerRepository.save(customer);
        Product product = newProduct(customer, "SKU-RT7", "BCRT7", "10", "8", "5", "0.5");
        stockPositive(a, customer, product, 5);
        stockPositive(b, customer, product, 5);
        newCoverage("USPS", "90000", "99999", "70");
        enableRouting(customer, List.of(b.warehouse().getId()));
        zone(a, 8);
        zone(b, 2);
        OutboundOrder order = outboundService.createOrder(TENANT, new OutboundService.CreateOutboundCommand(
                customer.getId(), a.warehouse().getId(), "USPS",
                OutboundOrder.ChannelType.WAREHOUSE_LABEL, "Hans", "DE", null, "Berlin",
                "1 Str", "90210", "USD", null,
                List.of(new OutboundService.LineSpec(product.getId(), 1))),
                customer.getAdminAccount(), OMS_OPERATOR);
        assertEquals(OutboundService.SubmitOutcome.SUBMITTED,
                outboundService.submit(TENANT, order.getId(), OMS_OPERATOR).outcome());
        OutboundOrder after = orderRepository.findByTenantIdAndId(TENANT, order.getId()).orElseThrow();
        assertEquals(a.warehouse().getId(), after.getWarehouseId());
        assertEquals(null, after.getRoutingTrace());
    }

    @Test
    void zoneImport_replacesCarrierWarehouseRows_andValidates() {
        WarehouseFixture a = newWarehouseFixture("WRT6A");
        int imported = routingService.importZones(TENANT, a.warehouse().getId(), "UPS", List.of(
                new WarehouseRoutingService.ZoneRow("90000", "91999", 2),
                new WarehouseRoutingService.ZoneRow("92000", "99999", 3)), OPERATOR);
        assertEquals(2, imported);
        assertEquals(2, routingService.listZones(TENANT, a.warehouse().getId(), "UPS").size());
        // 再次导入同仓同承运商 = 整表替换
        routingService.importZones(TENANT, a.warehouse().getId(), "UPS", List.of(
                new WarehouseRoutingService.ZoneRow("90000", "99999", 4)), OPERATOR);
        var rows = routingService.listZones(TENANT, a.warehouse().getId(), "UPS");
        assertEquals(1, rows.size());
        assertEquals(4, rows.get(0).getZone());
    }
}
