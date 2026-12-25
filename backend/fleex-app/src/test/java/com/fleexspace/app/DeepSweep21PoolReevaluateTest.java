package com.fleexspace.app;

import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十一轮·REJECTED 原地重评（backend/README §146）：落池型摄入
 * 拒绝（仓库配对缺失）配对修复后重推同单此前被判重吞掉永久丢失；
 * 现原地重评进池（同 docNo）。运营拒绝为终态，重推仍 duplicate。
 * TDD 先红后绿。
 */
class DeepSweep21PoolReevaluateTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired OrderPoolService poolService;
    @Autowired OrderPoolEntryRepository poolRepository;

    private OrderPoolService.PushOrderCommand cmd(String externalNo, String warehouseCode) {
        return new OrderPoolService.PushOrderCommand(externalNo, "ID-" + externalNo,
                null, null, warehouseCode, "USPS",
                "Buyer", "US", "CA", "LA", "1 Main", "90001",
                new BigDecimal("19.99"), "USD",
                List.of(new OrderPoolService.PushLine("SKU-D21", 1, "Widget",
                        null, null, null, null, new BigDecimal("19.99"))),
                null, java.util.Map.of());
    }

    @Test
    void ingestRejected_repushAfterPairingFixed_reevaluatesIntoPool() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D21P-" + n, "深挖二十一池租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D21WH" + n);
        w.setName("仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE8" + String.format("%02d", n));
        c.setName("池客户" + n);
        c.setAdminAccount("d21pool" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c = customerRepository.save(c);
        IntegrationConnection conn = connectionService.create(tid,
                new IntegrationConnectionService.CreateConnectionCommand(c.getId(),
                        "ERP-D21", IntegrationCanonical.Environment.PRODUCTION,
                        List.of(w.getId()), false, null, null), "op");
        connectionService.approve(tid, conn.getId(), "op");
        conn = connectionService.get(tid, conn.getId());

        // 仓库配对缺失 → 落池 REJECTED
        var first = poolService.push(conn, cmd("EXT-D21-1", "NO-SUCH-WH"), "body-1");
        assertEquals("REJECTED", first.outcome());
        assertEquals("REJECTED", first.status());

        // 配对修复（改推正确仓码）重推同单 → 原地重评进池，同 docNo
        var second = poolService.push(conn, cmd("EXT-D21-1", w.getCode()), "body-1");
        assertNotEquals("DUPLICATE", second.outcome(),
                "摄入拒绝重推不得被判重吞掉");
        assertEquals(first.poolDocNo(), second.poolDocNo(), "原地重评保留 docNo");
        OrderPoolEntry entry = poolRepository
                .findByTenantIdAndConnectionIdAndExternalOrderNo(tid, conn.getId(), "EXT-D21-1")
                .orElseThrow();
        assertNotEquals(OrderPoolEntry.Status.REJECTED, entry.getStatus(),
                "重评后不得仍 REJECTED: " + entry.getHoldReason());
        assertEquals(w.getId(), entry.getWarehouseId());

        // 运营拒绝终态：重推仍 duplicate，不复活
        var third = poolService.push(conn, cmd("EXT-D21-2", w.getCode()), "body-2");
        assertTrue(third.outcome().startsWith("ACCEPTED"), third.outcome());
        OrderPoolEntry e2 = poolRepository
                .findByTenantIdAndConnectionIdAndExternalOrderNo(tid, conn.getId(), "EXT-D21-2")
                .orElseThrow();
        poolService.reject(tid, e2.getId(), "运营判定不接", "op");
        var fourth = poolService.push(conn, cmd("EXT-D21-2", w.getCode()), "body-2");
        assertEquals("DUPLICATE", fourth.outcome(), "运营拒绝为终态，重推不复活");
        assertEquals("REJECTED", fourth.status());
    }
}
