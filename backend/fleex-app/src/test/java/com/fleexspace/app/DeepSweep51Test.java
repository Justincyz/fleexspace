package com.fleexspace.app;

import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformSyncRun;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.service.PlatformSyncService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖五十一轮（§149「库存推送假成功」销项）：启用库存同步但无
 * SKU/位置映射时整轮零回写，此前报 SUCCEEDED 并刷新
 * lastInventorySyncAt，运营误以为已同步。现明示 SKIPPED 且不刷
 * 同步时间（同未启用同步口径）。TDD 先红后绿。
 */
class DeepSweep51Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired PlatformConnectionRepository connectionRepository;
    @Autowired PlatformSyncService syncService;

    @Test
    void pushInventoryWithoutMappingsIsSkippedNotFakeSuccess() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D51-" + n, "深挖五十一租户" + n, "5PAE").getId();
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE8" + String.format("%02d", n));
        c.setName("库存假成功客户" + n);
        c.setAdminAccount("d51admin" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.setBalances(new HashMap<>(Map.of("USD", java.math.BigDecimal.ZERO)));
        c = customerRepository.save(c);

        PlatformConnection conn = new PlatformConnection();
        conn.setTenantId(tid);
        conn.setCustomerId(c.getId());
        conn.setPlatformCode("shopify");
        conn.setShopCode("d51-" + n + ".myshopify.com");
        conn.setInventorySyncEnabled(true);
        conn = connectionRepository.save(conn);

        PlatformSyncRun run = syncService.pushInventory(tid, conn.getId(), "test");
        assertEquals(PlatformSyncRun.Status.SKIPPED, run.getStatus(),
                "无映射零回写不得假报 SUCCEEDED");
        assertTrue(run.getErrorMessage() != null && run.getErrorMessage().contains("映射"),
                "SKIPPED 须明示缺映射根因: " + run.getErrorMessage());
        assertNull(connectionRepository.findByTenantIdAndId(tid, conn.getId())
                        .orElseThrow().getLastInventorySyncAt(),
                "未真同步不得刷新 lastInventorySyncAt");
    }
}
