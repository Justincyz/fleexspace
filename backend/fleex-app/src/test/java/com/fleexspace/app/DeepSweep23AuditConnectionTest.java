package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.repo.PlatformConnectionRepository;
import com.fleexspace.integration.service.CredentialCipher;
import com.fleexspace.integration.service.PlatformConnectionService;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十三轮（backend/README §147）：
 * ① 建角色此前零审计、建员工审计 actor 写新员工自己——现记创建者；
 * ② 平台连接变更面无行锁：双并发刷新轮换型令牌输家把赢家状态覆盖成
 *    AUTH_EXPIRED、解绑×刷新复活。现行锁串行 + 锁内重读，刷新恰一次。
 */
@TestPropertySource(properties = "fleex.platform.shopify.enabled=false")
class DeepSweep23AuditConnectionTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    static final AtomicInteger REFRESH_CALLS = new AtomicInteger();
    static volatile CountDownLatch refreshEntered;
    static volatile CountDownLatch refreshRelease;

    static class FakeShopifyAdapter implements PlatformCanonical.PlatformAdapter {
        @Override public String platformCode() { return "shopify"; }
        @Override public IntegrationCanonical.CapabilityMatrix capabilities() {
            return PlatformCanonical.platformChannel();
        }
        @Override public String buildAuthorizeUrl(PlatformCanonical.ShopRef shop, String state) {
            return "https://" + shop.shopCode() + "/authorize?state=" + state;
        }
        @Override public PlatformCanonical.OAuthTokens exchangeCode(
                PlatformCanonical.ShopRef shop, String code) {
            throw new UnsupportedOperationException();
        }
        @Override public PlatformCanonical.OAuthTokens refreshTokens(
                PlatformCanonical.ShopRef shop, String refreshToken) {
            REFRESH_CALLS.incrementAndGet();
            CountDownLatch entered = refreshEntered;
            CountDownLatch release = refreshRelease;
            if (entered != null && release != null) {
                entered.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("刷新放行超时");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            if (!"refresh-old".equals(refreshToken)) {
                // 轮换型平台：旧 refresh token 用过即作废
                throw new IllegalStateException("refresh token 已作废");
            }
            return new PlatformCanonical.OAuthTokens("access-new", "refresh-new",
                    Instant.now().plusSeconds(3600), Instant.now().plusSeconds(86400),
                    "read_orders");
        }
        @Override public boolean verifyWebhook(String shopCode, String topic, String signature,
                                               String rawBody) { return false; }
        @Override public boolean isDeauthorizationEvent(String topic) { return false; }
        @Override public PlatformCanonical.PlatformOrderRecord parseWebhookOrder(String topic,
                                                                                String rawBody) {
            return null;
        }
        @Override public PlatformCanonical.OrderPullPage pullOrders(
                PlatformCanonical.ShopRef shop, String accessToken, Instant watermark,
                String cursor) {
            return new PlatformCanonical.OrderPullPage(List.of(), null, watermark);
        }
        @Override public void setStock(PlatformCanonical.ShopRef shop, String accessToken,
                                       PlatformCanonical.InventoryLevelCommand cmd) {
        }
        @Override public void confirmShipment(PlatformCanonical.ShopRef shop, String accessToken,
                                              PlatformCanonical.ShipmentConfirmation c) {
        }
    }

    @TestConfiguration
    static class FakeAdapterConfig {
        @Bean
        PlatformCanonical.PlatformAdapter fakeShopifyAdapter() {
            return new FakeShopifyAdapter();
        }
    }

    @Autowired TenantService tenantService;
    @Autowired EmployeeService employeeService;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired PlatformConnectionRepository connectionRepository;
    @Autowired IntegrationConnectionRepository backingRepository;
    @Autowired PlatformConnectionService connectionService;
    @Autowired CredentialCipher cipher;

    @Test
    void createRoleAndEmployee_auditActorIsCreator() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D23E-" + n, "深挖二十三审计租户" + n, "5PAE").getId();
        var role = employeeService.createRole(tid, "深挖二十三角色" + n, Set.of(), Set.of(), "creator-a");
        employeeService.createEmployee(tid, "d23emp" + n, "员工" + n, "Passw0rd!", role.getId(),
                null, "creator-b");

        var roleAudit = auditLogRepository.findAll().stream()
                .filter(l -> l.getTenantId() != null && l.getTenantId() == tid
                        && "PLATFORM_ROLE_CREATED".equals(l.getAction()))
                .toList();
        assertEquals(1, roleAudit.size(), "建角色须落审计");
        assertEquals("creator-a", roleAudit.get(0).getActorAccount());

        var empAudit = auditLogRepository.findAll().stream()
                .filter(l -> l.getTenantId() != null && l.getTenantId() == tid
                        && "EMPLOYEE_CREATED".equals(l.getAction()))
                .toList();
        assertEquals(1, empAudit.size());
        assertEquals("creator-b", empAudit.get(0).getActorAccount(),
                "建员工审计 actor 须为创建者而非新员工自己");
        assertTrue(empAudit.get(0).getDetail().contains("account=d23emp" + n));
    }

    private PlatformConnection expiringConnection(long tid, int n) {
        IntegrationConnection backing = new IntegrationConnection();
        backing.setTenantId(tid);
        backing.setCustomerId(9000L + n);
        backing.setSourceSystemCode("shopify:d23-" + n);
        backing.setStatus(IntegrationConnection.Status.ACTIVE);
        backing = backingRepository.save(backing);
        PlatformConnection conn = new PlatformConnection();
        conn.setIntegrationConnectionId(backing.getId());
        conn.setTenantId(tid);
        conn.setCustomerId(9000L + n);
        conn.setPlatformCode("shopify");
        conn.setShopCode("d23-" + n + ".myshopify.com");
        conn.setStatus(PlatformConnection.Status.AUTHORIZED);
        conn.setAuthMethod(PlatformConnection.AuthMethod.OAUTH);
        conn.setAccessTokenCipher(cipher.encrypt("access-old"));
        conn.setRefreshTokenCipher(cipher.encrypt("refresh-old"));
        conn.setTokenExpiresAt(Instant.now().plusSeconds(60));
        return connectionRepository.save(conn);
    }

    @Test
    void concurrentAccessToken_refreshesExactlyOnce_bothGetNewToken() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D23C-" + n, "深挖二十三连接租户" + n, "5PAE").getId();
        PlatformConnection conn = expiringConnection(tid, n);
        REFRESH_CALLS.set(0);
        refreshEntered = new CountDownLatch(1);
        refreshRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> fa = pool.submit(() -> connectionService.accessToken(conn));
            // 赢家已进刷新（持行锁）；输家随后发起，须等锁后重读新令牌
            assertTrue(refreshEntered.await(30, TimeUnit.SECONDS));
            Future<String> fb = pool.submit(() -> connectionService.accessToken(conn));
            Thread.sleep(500);
            refreshRelease.countDown();
            assertEquals("access-new", fa.get(60, TimeUnit.SECONDS));
            assertEquals("access-new", fb.get(60, TimeUnit.SECONDS),
                    "输家须拿到赢家刷新后的新令牌而非二次刷新失败");
        } finally {
            pool.shutdownNow();
            refreshEntered = null;
            refreshRelease = null;
        }
        assertEquals(1, REFRESH_CALLS.get(), "并发取令牌刷新恰一次");
        PlatformConnection after = connectionRepository.findByTenantIdAndId(tid, conn.getId())
                .orElseThrow();
        assertEquals(PlatformConnection.Status.AUTHORIZED, after.getStatus());
    }

    @Test
    void disconnectRacingRefresh_staysDisabled_tokensCleared() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D23D-" + n, "深挖二十三解绑租户" + n, "5PAE").getId();
        PlatformConnection conn = expiringConnection(tid, n);
        REFRESH_CALLS.set(0);
        refreshEntered = new CountDownLatch(1);
        refreshRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> refresh = pool.submit(() -> {
                try {
                    return connectionService.accessToken(conn);
                } catch (BizException e) {
                    return "ERR:" + e.getMessage();
                }
            });
            assertTrue(refreshEntered.await(30, TimeUnit.SECONDS));
            Future<?> disconnect = pool.submit(() -> {
                connectionService.disconnect(tid, conn.getId(), "op", "解绑");
                return null;
            });
            Thread.sleep(500);
            refreshRelease.countDown();
            refresh.get(60, TimeUnit.SECONDS);
            disconnect.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            refreshEntered = null;
            refreshRelease = null;
        }
        PlatformConnection after = connectionRepository.findByTenantIdAndId(tid, conn.getId())
                .orElseThrow();
        assertEquals(PlatformConnection.Status.DISABLED, after.getStatus(),
                "解绑后不得被并发刷新复活为 AUTHORIZED");
        assertNull(after.getAccessTokenCipher());
        assertNull(after.getRefreshTokenCipher());
        // 解绑后取令牌明示拒绝
        assertThrows(BizException.class, () -> connectionService.accessToken(after));
    }
}
