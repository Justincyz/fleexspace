package com.fleexspace.integration.service;

import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.domain.PlatformLocationMapping;
import com.fleexspace.integration.domain.PlatformSkuMapping;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.repo.OrderPoolLineRepository;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.repo.PlatformLocationMappingRepository;
import com.fleexspace.integration.repo.PlatformSkuMappingRepository;
import com.fleexspace.inventory.service.InventoryChangedEvent;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.OutboundParcelRepository;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十八轮·平台适配器异常面（backend/README §144）：webhook 无连接状态门、
 * 无已出库包裹自动确认静默、库存防抖无限顺延。TDD 先红后绿。
 */
class DeepSweep18PlatformTest {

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

    @SuppressWarnings("unchecked")
    private static <T> T repo(Class<T> type, Map<String, Object> answers) {
        return (T) Proxy.newProxyInstance(DeepSweep18PlatformTest.class.getClassLoader(),
                new Class<?>[]{type}, (proxy, method, args) -> {
                    if (answers.containsKey(method.getName())) {
                        Object v = answers.get(method.getName());
                        return v instanceof java.util.function.Supplier<?> s ? s.get() : v;
                    }
                    if ("save".equals(method.getName())) {
                        return args[0];
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private PlatformConnection conn(PlatformConnection.Status status) {
        PlatformConnection conn = new PlatformConnection();
        conn.setId(7L);
        conn.setTenantId(1L);
        conn.setCustomerId(10L);
        conn.setPlatformCode("shopify");
        conn.setShopCode("demo.myshopify.com");
        conn.setIntegrationConnectionId(99L);
        conn.setStatus(status);
        return conn;
    }

    @Test
    void webhookFromDisabledConnectionNotIngested() {
        PlatformConnection conn = conn(PlatformConnection.Status.DISABLED);
        RecordingSupport support = new RecordingSupport();
        PlatformConnectionService connService = new PlatformConnectionService(
                null, null, null, null, null, null, null, null, null, null, null, null) {
            @Override
            public String webhookSecret(PlatformConnection c) {
                return null;
            }
        };
        PlatformCanonical.PlatformAdapter adapter = new DeepSweep12PlatformSyncTest.FakeAdapter() {
            @Override
            public PlatformCanonical.OrderPullPage pullOrders(PlatformCanonical.ShopRef shop,
                                                         String accessToken, Instant since,
                                                         String cursor) {
                throw new UnsupportedOperationException();
            }

            @Override
            public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic, String body) {
                throw new AssertionError("未授权连接不得解析摄入订单");
            }
        };
        PlatformSyncService service = new PlatformSyncService(
                repo(PlatformConnectionRepository.class,
                        Map.of("findByPlatformCodeAndShopCode", Optional.of(conn))),
                null, null, null, null, connService, null, support, null,
                new PlatformAdapterRegistry(List.of(adapter)), null, null, null, null);
        var receipt = service.receiveWebhook("shopify", "demo.myshopify.com",
                "orders/create", "evt-1", "sig", "{}");
        assertEquals("IGNORED_UNAUTHORIZED", receipt.outcome());
        assertFalse(support.raised.isEmpty(), "未授权 webhook 须绑异常队列落点");
    }

    @Test
    void autoConfirmWithoutShippedParcelsRaises() {
        OrderPoolEntry pool = new OrderPoolEntry();
        pool.setId(5L);
        pool.setTenantId(1L);
        pool.setConnectionId(99L);
        pool.setWarehouseId(3L);
        pool.setDocNo("POOL1801");
        pool.setSourceType(IntegrationCanonical.SourceType.CHANNEL_STORE);
        OutboundOrder order = new OutboundOrder();
        order.setId(8L);
        RecordingSupport support = new RecordingSupport();
        PlatformAutoConfirmService service = new PlatformAutoConfirmService(
                repo(OrderPoolEntryRepository.class,
                        Map.of("findByTenantIdAndOutboundOrderId", Optional.of(pool))),
                repo(OrderPoolLineRepository.class,
                        Map.of("findByTenantIdAndPoolEntryIdOrderByIdAsc", List.of())),
                repo(PlatformConnectionRepository.class,
                        Map.of("findByTenantIdAndIntegrationConnectionId",
                                Optional.of(conn(PlatformConnection.Status.AUTHORIZED)))),
                null,
                repo(OutboundOrderRepository.class,
                        Map.of("findByTenantIdAndId", Optional.of(order))),
                repo(OutboundParcelRepository.class,
                        Map.of("findByTenantIdAndOutboundOrderIdOrderByParcelNo", List.of())),
                null, support, null);
        assertEquals(0, service.autoConfirm(1L, 8L, "op"));
        assertFalse(support.raised.isEmpty(),
                "平台单出库完成但无已出库包裹须绑异常队列，不得静默");
    }

    @Test
    void inventoryDebounceHasMaxWait() {
        PlatformConnection conn = conn(PlatformConnection.Status.AUTHORIZED);
        conn.setInventorySyncEnabled(true);
        PlatformSkuMapping sku = new PlatformSkuMapping();
        sku.setStatus(PlatformSkuMapping.Status.ACTIVE);
        sku.setProductId(20L);
        PlatformLocationMapping loc = new PlatformLocationMapping();
        loc.setStatus(PlatformLocationMapping.Status.ACTIVE);
        loc.setWarehouseId(3L);
        IntegrationMessage pending = new IntegrationMessage();
        pending.setMessageType(PlatformInventoryAutoPushService.MESSAGE_TYPE);
        pending.setDedupKey(PlatformInventoryAutoPushService.MESSAGE_TYPE + ":7:1");
        pending.setStatus(IntegrationMessage.Status.PENDING);
        try {
            var f = com.fleexspace.common.domain.BaseEntity.class.getDeclaredField("createdAt");
            f.setAccessible(true);
            f.set(pending, Instant.now().minusSeconds(3600));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        pending.setNextRetryAt(Instant.now().minusSeconds(10));
        PlatformInventoryAutoPushService service = new PlatformInventoryAutoPushService(
                repo(PlatformConnectionRepository.class,
                        Map.of("findByTenantIdAndStatus", List.of(conn),
                                "findByTenantIdAndIdLocked", Optional.of(conn))),
                repo(PlatformSkuMappingRepository.class,
                        Map.of("findByTenantIdAndPlatformConnectionId", List.of(sku))),
                repo(PlatformLocationMappingRepository.class,
                        Map.of("findByTenantIdAndPlatformConnectionId", List.of(loc))),
                repo(IntegrationMessageRepository.class,
                        Map.of("findByTenantIdAndDirectionAndStatusAndMessageTypeOrderByIdAsc",
                                List.of(pending))),
                null, new RecordingSupport(), null, 60);
        service.enqueueForChange(new InventoryChangedEvent(1L, 10L, 3L, 20L, "op"));
        assertTrue(!pending.getNextRetryAt().isAfter(Instant.now().plusSeconds(5)),
                "防抖顺延须有最大等待上限，持续变动不得无限推迟回写: " + pending.getNextRetryAt());
    }
}
