package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.service.ExceptionParcelService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖四十六轮（§149 登记销项两项）：① 退货/异常包裹产品归属未校验——
 * 退件行/异常件可挂他客户（乃至幽灵）产品，处置上架与计费归属错位；
 * ② 退货空行卡 COUNTED——无行/清点全零结束清点后无处置入口可触发
 * maybeComplete，单据永久停 COUNTED、费用单不生成。TDD 先红后绿。
 */
class DeepSweep46Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d46-op";

    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired ProductRepository productRepository;
    @Autowired CustomerService customerService;
    @Autowired ReturnService returnService;
    @Autowired ExceptionParcelService exceptionParcelService;

    private record Fx(long tid, Warehouse wh, Location loc, Customer custA, Customer custB, Product prodA) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D46-" + n, "深挖四十六租户" + n, "5PAE").getId();
        Warehouse wh = new Warehouse();
        wh.setTenantId(tid);
        wh.setCode("D46WH-" + n);
        wh.setName("D46WH-" + n);
        wh.setCurrency("USD");
        wh.setTimezone("America/Los_Angeles");
        wh.setEnabled(true);
        wh = warehouseRepository.save(wh);
        Zone zone = new Zone();
        zone.setTenantId(tid);
        zone.setWarehouseId(wh.getId());
        zone.setCode("D46Z-" + n);
        zone.setType(Zone.ZoneType.POSITIVE);
        zone = zoneRepository.save(zone);
        Location loc = new Location();
        loc.setTenantId(tid);
        loc.setZoneId(zone.getId());
        loc.setCode("D46L-" + n);
        loc = locationRepository.save(loc);
        Customer a = newCustomer(tid, n, "A", wh.getId());
        Customer b = newCustomer(tid, n, "B", wh.getId());
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(a.getId());
        p.setSku("D46-A1-" + n);
        p.setName("D46-A1-" + n);
        p.setStatus(Product.Status.APPROVED);
        p = productRepository.save(p);
        return new Fx(tid, wh, loc, a, b, p);
    }

    private Customer newCustomer(long tid, int n, String tag, long warehouseId) {
        String account = "d46" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "深挖四十六客户" + tag + n, tag + " Co.", "US", account, "D46!23456789",
                account + "@example.com", "18900000046", true,
                Set.of(warehouseId), account + "@example.com", "18900000046"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    @Test
    void productOwnership_returnAndExceptionParcelRejected() {
        Fx fx = scenario();
        // 退件行挂他客户产品 → 拒绝（同入库口径）
        assertThrows(BizException.class, () -> returnService.createReturn(fx.tid(),
                new ReturnService.CreateReturnCommand(ReturnOrder.Type.BUYER, fx.custB().getId(),
                        fx.wh().getId(), "D46-TRK-1", null, false,
                        List.of(new ReturnService.LineSpec(fx.prodA().getId(), 1))), OP));
        // 退件行挂幽灵产品 → 拒绝
        assertThrows(BizException.class, () -> returnService.createReturn(fx.tid(),
                new ReturnService.CreateReturnCommand(ReturnOrder.Type.BUYER, fx.custA().getId(),
                        fx.wh().getId(), "D46-TRK-2", null, false,
                        List.of(new ReturnService.LineSpec(999999999L, 1))), OP));
        // 异常件挂他客户产品 → 拒绝
        assertThrows(BizException.class, () -> exceptionParcelService.register(fx.tid(),
                new ExceptionParcelService.RegisterCommand(fx.wh().getId(), ExceptionParcel.Type.DAMAGED,
                        "D46-TRK-3", fx.custB().getId(), fx.prodA().getId(), 1, fx.loc().getId(),
                        null, "破损"), OP));
        // 本客户产品正向放行
        ReturnOrder ok = returnService.createReturn(fx.tid(),
                new ReturnService.CreateReturnCommand(ReturnOrder.Type.BUYER, fx.custA().getId(),
                        fx.wh().getId(), "D46-TRK-4", null, false,
                        List.of(new ReturnService.LineSpec(fx.prodA().getId(), 1))), OP);
        assertEquals(ReturnOrder.Status.FORECAST, ok.getStatus());
    }

    @Test
    void closeCounting_emptyOrZeroLinesCompletes() {
        Fx fx = scenario();
        // 无行退件：到仓 → 结束清点 → 应直接 PROCESSED，不卡 COUNTED
        ReturnOrder empty = returnService.createReturn(fx.tid(),
                new ReturnService.CreateReturnCommand(ReturnOrder.Type.BUYER, fx.custA().getId(),
                        fx.wh().getId(), "D46-TRK-5", null, false, List.of()), OP);
        returnService.registerArrival(fx.tid(), empty.getId(), OP);
        ReturnOrder closedEmpty = returnService.closeCounting(fx.tid(), empty.getId(), true, OP);
        assertEquals(ReturnOrder.Status.PROCESSED, closedEmpty.getStatus(),
                "空行退件结束清点应完成处置");
        // 有行但清点全零（整单未到货）：结束清点同样完成
        ReturnOrder zero = returnService.createReturn(fx.tid(),
                new ReturnService.CreateReturnCommand(ReturnOrder.Type.BUYER, fx.custA().getId(),
                        fx.wh().getId(), "D46-TRK-6", null, false,
                        List.of(new ReturnService.LineSpec(fx.prodA().getId(), 3))), OP);
        returnService.registerArrival(fx.tid(), zero.getId(), OP);
        ReturnOrder closedZero = returnService.closeCounting(fx.tid(), zero.getId(), true, OP);
        assertEquals(ReturnOrder.Status.PROCESSED, closedZero.getStatus(),
                "清点全零退件结束清点应完成处置");
    }
}
