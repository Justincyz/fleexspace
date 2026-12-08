package com.fleexspace.app;

import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningMessageService;
import com.fleexspace.platform.service.WarningRuleService;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.service.ExceptionParcelService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 预警事件钩子链（领域事件点 → 即时评估 → 消息落点）：
 * ① 入库完成收货生成差异（少收）→ INBOUND_DISCREPANCY 消息；
 * ② 异常件登记破损（带客户）→ INBOUND_DAMAGE 消息；无客户破损件不生成（落点在异常件队列本身）。
 * 造景走真实领域服务全链，不直写消息表。
 */
class WarningHookChainTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "hook-test";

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
    InboundService inboundService;
    @Autowired
    InboundLineRepository inboundLineRepository;
    @Autowired
    ExceptionParcelService exceptionParcelService;
    @Autowired
    WarningRuleService ruleService;
    @Autowired
    WarningMessageService messageService;

    private record Fx(long tenantId, long warehouseId, long locationId, Customer customer, Product sku) {
    }

    private Fx scenario(WarningCondition... conditions) {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-WH-" + n, "预警钩子租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("HOOKWH" + n);
        w.setName("HOOKWH" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        warehouseRepository.save(w);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(w.getId());
        zone.setCode("HOOKZ" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone.setEnabled(true);
        zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("HOOKL" + n);
        loc.setEnabled(true);
        locationRepository.save(loc);
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "钩子客户-" + n, "Hook Co.", "US", "hookcust" + n, "Hook!234567",
                "hook" + n + "@example.com", "18900000011", true,
                Set.of(w.getId()), "hook" + n + "@example.com", "18900000011"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(c.getId());
        p.setSku("HOOK-SKU-" + n);
        p.setName("HOOK-SKU-" + n);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        productRepository.save(p);
        ruleService.create(tid, new WarningRuleService.SaveCommand("钩子规则",
                WarningRule.RemindType.SYSTEM_NOTICE, null,
                java.util.Arrays.stream(conditions).map(cd -> new WarningConditionSpec(cd, null)).toList(),
                true), OP);
        return new Fx(tid, w.getId(), loc.getId(), c, p);
    }

    private int messageCount(long tid, String type) {
        return messageService.list(tid, new WarningMessageService.MessageFilter(
                type, null, null, null, null, null, null, null, null)).size();
    }

    @Test
    void finishReceiving_shortage_generatesDiscrepancyWarning() {
        Fx fx = scenario(WarningCondition.INBOUND_DISCREPANCY);
        InboundOrder order = inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                fx.customer().getId(), fx.warehouseId(), InboundOrder.ArrivalType.CARTON, "HOOK-IN-1", null,
                List.of(new InboundService.LineSpec(fx.sku().getId(), 5))), OP);
        inboundService.submit(fx.tenantId(), order.getId(), OP);
        inboundService.approve(fx.tenantId(), order.getId(), OP);
        var line = inboundLineRepository.findByTenantIdAndInboundOrderId(fx.tenantId(), order.getId()).get(0);
        // 预报 5 实收 3 → 完成收货生成少收差异 → 钩子即时评估
        inboundService.receive(fx.tenantId(), new InboundService.ReceiveCommand(
                order.getId(), List.of(new InboundService.ReceiveLine(line.getId(), 3)), false), OP);
        inboundService.finishReceiving(fx.tenantId(), order.getId(), OP);
        assertEquals(1, messageCount(fx.tenantId(), "INBOUND_DISCREPANCY"));
        var msg = messageService.list(fx.tenantId(), new WarningMessageService.MessageFilter(
                "INBOUND_DISCREPANCY", null, null, null, null, null, null, null, null)).get(0);
        assertEquals(order.getDocNo(), msg.getDocNo());
        assertEquals(fx.customer().getId(), msg.getCustomerId());
        assertEquals(fx.warehouseId(), msg.getWarehouseId());
    }

    @Test
    void exceptionParcel_damagedWithCustomer_generatesDamageWarning_withoutCustomerSkips() {
        Fx fx = scenario(WarningCondition.INBOUND_DAMAGE);
        exceptionParcelService.register(fx.tenantId(), new ExceptionParcelService.RegisterCommand(
                fx.warehouseId(), ExceptionParcel.Type.DAMAGED, "HOOK-TRK-DMG", fx.customer().getId(),
                fx.sku().getId(), 1, fx.locationId(), null, "外箱破损"), OP);
        assertEquals(1, messageCount(fx.tenantId(), "INBOUND_DAMAGE"));
        // 无客户现场件：落点在异常件队列本身，不生成预警消息
        exceptionParcelService.register(fx.tenantId(), new ExceptionParcelService.RegisterCommand(
                fx.warehouseId(), ExceptionParcel.Type.DAMAGED, "HOOK-TRK-DMG2", null,
                fx.sku().getId(), 1, fx.locationId(), null, "外箱破损"), OP);
        assertEquals(1, messageCount(fx.tenantId(), "INBOUND_DAMAGE"));
    }
}
