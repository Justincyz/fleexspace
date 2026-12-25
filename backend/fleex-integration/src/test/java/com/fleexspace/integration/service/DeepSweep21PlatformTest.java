package com.fleexspace.integration.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformSyncRun;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.repo.PlatformSyncRunRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十一轮·平台整包 A 摄入（backend/README §146）：逐单隔离（毒单
 * 不饿死其后订单、本轮 PARTIAL 水位不推进）+ 取消传播（存量池单走
 * 取消状态机、无存量计数排除、已放行绑异常队列）。TDD 先红后绿。
 */
class DeepSweep21PlatformTest {

    private static PlatformCanonical.PlatformOrderRecord record(String id, boolean cancelled) {
        return new PlatformCanonical.PlatformOrderRecord(id, "#" + id,
                cancelled ? "CANCELLED" : "UNFULFILLED", !cancelled, cancelled,
                cancelled ? "订单已取消，硬排除不进池" : null, null, null,
                "Buyer", "US", "CA", "LA", "1 Main", "90001",
                null, "USD", Instant.parse("2026-12-24T00:00:00Z"),
                Instant.parse("2026-12-24T01:00:00Z"),
                List.of(new PlatformCanonical.PlatformOrderLine("li-1", "SKU-1", 1,
                        "Widget", null)),
                Map.of());
    }

    static class StubPool extends OrderPoolService {
        final List<String> pushed = new ArrayList<>();
        final List<String> cancelledIds = new ArrayList<>();
        String cancelOutcome = "CANCELLED";

        StubPool() {
            super(null, null, null, null, null, null, null, null, null, null,
                    null, null, null, null, null, null,
                    (PlatformTransactionManager) Proxy.newProxyInstance(
                            DeepSweep21PlatformTest.class.getClassLoader(),
                            new Class<?>[]{PlatformTransactionManager.class},
                            (proxy, method, args) -> {
                                throw new UnsupportedOperationException(method.getName());
                            }));
        }

        @Override
        public PushReceipt push(IntegrationConnection conn, PushOrderCommand cmd,
                                String rawBody) {
            pushed.add(cmd.externalOrderNo());
            if ("POISON".equals(cmd.externalOrderNo())) {
                throw new IllegalStateException("毒单摄入爆炸");
            }
            return new PushReceipt("ACCEPTED", "POOL-" + cmd.externalOrderNo(),
                    cmd.externalOrderNo(), "PENDING_RELEASE", false, List.of(), null);
        }

        @Override
        public PushReceipt cancel(IntegrationConnection conn, String externalOrderNo,
                                  String operator) {
            cancelledIds.add(externalOrderNo);
            if ("NO-STOCK".equals(externalOrderNo)) {
                throw new BizException(ErrorCode.NOT_FOUND, "订单不存在: " + externalOrderNo);
            }
            return new PushReceipt(cancelOutcome, "POOL-" + externalOrderNo,
                    externalOrderNo,
                    "CANCELLED".equals(cancelOutcome) ? "CANCELLED" : "RELEASED",
                    false, List.of(), null);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T saveOnlyRepo(Class<T> type) {
        return (T) Proxy.newProxyInstance(DeepSweep21PlatformTest.class.getClassLoader(),
                new Class<?>[]{type}, (proxy, method, args) -> {
                    if ("save".equals(method.getName())) {
                        return args[0];
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private PlatformSyncService service(List<PlatformCanonical.PlatformOrderRecord> page,
                                        StubPool pool,
                                        DeepSweep18PlatformTest.RecordingSupport support) {
        PlatformConnection conn = new PlatformConnection();
        conn.setTenantId(1L);
        conn.setCustomerId(10L);
        conn.setPlatformCode("shopify");
        conn.setShopCode("demo.myshopify.com");
        conn.setIntegrationConnectionId(99L);
        conn.setStatus(PlatformConnection.Status.AUTHORIZED);
        conn.setOrderWatermark(Instant.parse("2026-12-23T00:00:00Z"));
        var adapter = new DeepSweep12PlatformSyncTest.FakeAdapter() {
            @Override
            public PlatformCanonical.OrderPullPage pullOrders(
                    PlatformCanonical.ShopRef shop, String accessToken,
                    Instant since, String cursor) {
                return new PlatformCanonical.OrderPullPage(page, null,
                        Instant.parse("2026-12-24T02:00:00Z"));
            }
        };
        IntegrationConnectionService backing = new IntegrationConnectionService(
                null, null, null, null, null, null, null) {
            @Override
            public IntegrationConnection get(Long tenantId, Long connectionId) {
                IntegrationConnection c = new IntegrationConnection();
                c.setTenantId(tenantId);
                return c;
            }
        };
        return new PlatformSyncService(
                saveOnlyRepo(PlatformConnectionRepository.class), null, null,
                saveOnlyRepo(PlatformSyncRunRepository.class), null,
                new DeepSweep12PlatformSyncTest.FakeConnectionService(conn),
                backing, support, pool,
                new PlatformAdapterRegistry(List.of(adapter)), null, null, null, null);
    }

    @Test
    void pullOrders_poisonOrderIsolated_laterOrdersStillIngested_partial() {
        StubPool pool = new StubPool();
        var support = new DeepSweep18PlatformTest.RecordingSupport();
        PlatformSyncRun run = service(List.of(
                record("POISON", false), record("GOOD-1", false)),
                pool, support).pullOrders(1L, 5L, "op");
        assertEquals(List.of("POISON", "GOOD-1"), pool.pushed,
                "毒单之后订单不得饥饿");
        assertEquals(1, run.getAccepted());
        assertEquals(1, run.getRejected());
        assertEquals(PlatformSyncRun.Status.PARTIAL, run.getStatus());
        assertTrue(support.raised.stream().anyMatch(r -> r.contains("POISON")),
                "毒单须绑异常落点: " + support.raised);
    }

    @Test
    void pullOrders_cancelledPropagatesToPool_noStockExcluded_releasedRaises() {
        StubPool pool = new StubPool();
        var support = new DeepSweep18PlatformTest.RecordingSupport();
        PlatformSyncRun run = service(List.of(
                record("CXL-1", true), record("NO-STOCK", true)),
                pool, support).pullOrders(1L, 5L, "op");
        assertEquals(List.of("CXL-1", "NO-STOCK"), pool.cancelledIds,
                "取消单须传播到存量池单取消状态机");
        assertEquals(1, run.getAccepted(), "存量取消成功计数");
        assertEquals(1, run.getExcluded(), "无存量取消单计数排除不进池");
        assertTrue(pool.pushed.isEmpty(), "取消单不得进池");

        StubPool releasedPool = new StubPool();
        releasedPool.cancelOutcome = "CANCEL_REJECTED";
        var support2 = new DeepSweep18PlatformTest.RecordingSupport();
        PlatformSyncRun run2 = service(List.of(record("CXL-2", true)),
                releasedPool, support2).pullOrders(1L, 5L, "op");
        assertEquals(1, run2.getRejected());
        assertTrue(support2.raised.stream()
                        .anyMatch(r -> r.contains("CXL-2") && r.contains("截单")),
                "已放行遇平台取消须绑异常队列人工截单: " + support2.raised);
    }
}
