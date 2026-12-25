package com.fleexspace.integration.service;

import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformSyncRun;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.repo.PlatformSyncRunRepository;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十二轮平台异常面红测：
 * 1. 拉单分页守卫耗尽（游标永不结束）不得静默截断后推进水位——
 *    截断页之后订单永久漏拉，须 PARTIAL + 水位不推进 + 异常队列落点；
 * 2. 拉单整轮失败（适配器抛错）须绑异常队列，不得只落同步运行记录静默。
 */
class DeepSweep12PlatformSyncTest {

    private static final Instant WATERMARK = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant PAGE_WATERMARK = Instant.parse("2026-12-02T00:00:00Z");

    /** 记录异常落点的替身支撑服务。 */
    static class RecordingSupport extends IntegrationSupportService {
        final List<String> raised = new ArrayList<>();

        RecordingSupport() {
            super(null, null, null);
        }

        @Override
        public IntegrationExceptionRecord raise(Long tenantId, Long connectionId, Long poolEntryId,
                                                Long warehouseId,
                                                IntegrationExceptionRecord.Type type,
                                                String reason, String ownerAccount) {
            raised.add(type + ":" + reason);
            return new IntegrationExceptionRecord();
        }

        @Override
        public IntegrationExceptionRecord raiseIndependent(Long tenantId, Long connectionId,
                                                           Long poolEntryId, Long warehouseId,
                                                           IntegrationExceptionRecord.Type type,
                                                           String reason, String ownerAccount) {
            return raise(tenantId, connectionId, poolEntryId, warehouseId, type, reason, ownerAccount);
        }
    }

    static class FakeConnectionService extends PlatformConnectionService {
        private final PlatformConnection conn;

        FakeConnectionService(PlatformConnection conn) {
            super(null, null, null, null, null, null, null, null, null, null, null, null);
            this.conn = conn;
        }

        @Override
        public PlatformConnection get(Long tenantId, Long id) {
            return conn;
        }

        @Override
        public String accessToken(PlatformConnection c) {
            return "token";
        }
    }

    abstract static class FakeAdapter implements PlatformCanonical.PlatformAdapter {
        @Override public String platformCode() { return "shopify"; }
        @Override public IntegrationCanonical.CapabilityMatrix capabilities() {
            return PlatformCanonical.platformChannel();
        }
        @Override public String buildAuthorizeUrl(PlatformCanonical.ShopRef shop, String state) {
            return "https://example.invalid/auth";
        }
        @Override public PlatformCanonical.OAuthTokens exchangeCode(
                PlatformCanonical.ShopRef shop, String code) {
            throw new UnsupportedOperationException();
        }
        @Override public PlatformCanonical.OAuthTokens refreshTokens(
                PlatformCanonical.ShopRef shop, String refreshToken) {
            throw new UnsupportedOperationException();
        }
        @Override public boolean verifyWebhook(String shopCode, String topic, String signature,
                                               String rawBody) {
            return true;
        }
        @Override public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic,
                                                                                String rawBody) {
            return null;
        }
        @Override public boolean isDeauthorizationEvent(String topic) { return false; }
        @Override public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                                       PlatformCanonical.InventoryLevelCommand command) {
        }
        @Override public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                              PlatformCanonical.ShipmentConfirmation confirmation) {
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T saveOnlyRepo(Class<T> type) {
        return (T) Proxy.newProxyInstance(DeepSweep12PlatformSyncTest.class.getClassLoader(),
                new Class<?>[]{type}, (proxy, method, args) -> {
                    if ("save".equals(method.getName())) {
                        return args[0];
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private PlatformConnection conn() {
        PlatformConnection conn = new PlatformConnection();
        conn.setTenantId(1L);
        conn.setCustomerId(10L);
        conn.setPlatformCode("shopify");
        conn.setShopCode("demo.myshopify.com");
        conn.setShopName("Demo");
        conn.setIntegrationConnectionId(99L);
        conn.setOrderWatermark(WATERMARK);
        return conn;
    }

    private PlatformSyncService service(PlatformConnection conn,
                                        PlatformCanonical.PlatformAdapter adapter,
                                        RecordingSupport support) {
        return new PlatformSyncService(
                saveOnlyRepo(PlatformConnectionRepository.class), null, null,
                saveOnlyRepo(PlatformSyncRunRepository.class), null,
                new FakeConnectionService(conn), null, support, null,
                new PlatformAdapterRegistry(List.of(adapter)), null, null, null, null);
    }

    @Test
    void pullOrdersPaginationGuardExhausted_partialNoWatermarkAdvance_exceptionRaised() {
        PlatformConnection conn = conn();
        RecordingSupport support = new RecordingSupport();
        // 游标永不结束（平台分页异常/游标重复）：每页空单 + 新游标 + 更晚水位
        FakeAdapter adapter = new FakeAdapter() {
            private int page = 0;

            @Override
            public PlatformCanonical.OrderPullPage pullOrders(PlatformCanonical.ShopRef shop,
                                                              String accessToken, Instant since,
                                                              String cursor) {
                return new PlatformCanonical.OrderPullPage(List.of(),
                        "cursor-" + (++page), PAGE_WATERMARK);
            }
        };

        PlatformSyncRun run = service(conn, adapter, support).pullOrders(1L, 5L, "op");

        assertEquals(PlatformSyncRun.Status.PARTIAL, run.getStatus(),
                "分页未走完不得报 SUCCEEDED");
        assertEquals(WATERMARK, conn.getOrderWatermark(),
                "分页截断后推进水位 = 截断页之后订单永久漏拉");
        assertTrue(support.raised.stream().anyMatch(r -> r.contains("分页")),
                "截断须绑异常队列落点，实际: " + support.raised);
    }

    @Test
    void pullOrdersAdapterFailure_exceptionRaisedNotSilent() {
        PlatformConnection conn = conn();
        RecordingSupport support = new RecordingSupport();
        FakeAdapter adapter = new FakeAdapter() {
            @Override
            public PlatformCanonical.OrderPullPage pullOrders(PlatformCanonical.ShopRef shop,
                                                              String accessToken, Instant since,
                                                              String cursor) {
                throw new IllegalStateException("Shopify GraphQL 错误: [Throttled]");
            }
        };

        PlatformSyncRun run = service(conn, adapter, support).pullOrders(1L, 5L, "op");

        assertEquals(PlatformSyncRun.Status.FAILED, run.getStatus());
        assertEquals(WATERMARK, conn.getOrderWatermark());
        assertTrue(support.raised.stream().anyMatch(r -> r.contains("Throttled")),
                "整轮失败须绑异常队列（类注释口径），实际: " + support.raised);
    }
}
