package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.canonical.PlatformCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.PlatformConnection;
import com.fleexspace.integration.repo.IntegrationConnectionRepository;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.PlatformConnectionService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖五十二轮 / D-141-01：平台授权成功路（custom token 录入与 OAuth
 * 回调同源）此前只把 backing 连接转 ACTIVE 并填审核留痕，app_key /
 * secret_cipher 恒空，撞真库 ck_int_connection_shape（ACTIVE 须凭证
 * + 审核成对）整事务失败——授权成功路从未在真库跑通（集成测试
 * create-drop 无迁移 CHECK，未能暴露）。修复：backing 转 ACTIVE 时
 * 签发不披露的内部凭证补齐形状；backing 不可经 ERP 连接面审核/
 * 轮换/改状态误用（其生命周期归平台连接）。
 */
@TestPropertySource(properties = "fleex.platform.shopify.enabled=false")
class DeepSweep52Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d52-op";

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
            return new PlatformCanonical.OAuthTokens("oauth-access", "oauth-refresh",
                    Instant.now().plusSeconds(3600), Instant.now().plusSeconds(86400),
                    "read_orders");
        }
        @Override public PlatformCanonical.OAuthTokens refreshTokens(
                PlatformCanonical.ShopRef shop, String refreshToken) {
            throw new UnsupportedOperationException();
        }
        @Override public boolean supportsCustomToken() { return true; }
        @Override public PlatformCanonical.ShopProfile verifyCustomToken(
                PlatformCanonical.ShopRef shop, String accessToken) {
            return new PlatformCanonical.ShopProfile(shop.shopCode(), "Demo", "USD",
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
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired PlatformConnectionService platformConnectionService;
    @Autowired IntegrationConnectionService integrationConnectionService;
    @Autowired IntegrationConnectionRepository integrationConnectionRepository;

    private record Fx(long tid, PlatformConnection conn) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D52-" + n, "深挖五十二租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D52WH" + n);
        w.setName("仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("客户" + n);
        c.setAdminAccount("d52cust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("1000.0000"));
        c = customerRepository.save(c);
        PlatformConnection conn = platformConnectionService.create(tid,
                new PlatformConnectionService.CreateCommand(c.getId(), "shopify",
                        "d52-" + n + ".myshopify.com", "Demo", null, List.of(w.getId()),
                        false, null, null), OP);
        return new Fx(tid, conn);
    }

    private IntegrationConnection backing(Fx fx) {
        return integrationConnectionRepository
                .findByTenantIdAndId(fx.tid(), fx.conn().getIntegrationConnectionId())
                .orElseThrow();
    }

    /** ck_int_connection_shape 的 ACTIVE 形状：凭证 + 审核留痕成对非空。 */
    private void assertActiveShape(IntegrationConnection backing) {
        assertEquals(IntegrationConnection.Status.ACTIVE, backing.getStatus());
        assertNotNull(backing.getAppKey(), "ACTIVE backing 须有 app_key（形状约束）");
        assertNotNull(backing.getSecretCipher(), "ACTIVE backing 须有 secret_cipher（形状约束）");
        assertNotNull(backing.getApprovedBy());
        assertNotNull(backing.getApprovedAt());
    }

    @Test
    void customTokenAndOauthAuthorizationCompleteBackingShape() {
        // custom token 录入成功路
        Fx fx = scenario();
        platformConnectionService.connectCustomToken(fx.tid(), fx.conn().getId(),
                "shpat_good", null, OP);
        IntegrationConnection backing = backing(fx);
        assertActiveShape(backing);
        String appKey = backing.getAppKey();

        // 重录 token（换 token）backing 凭证不轮换、形状保持
        platformConnectionService.connectCustomToken(fx.tid(), fx.conn().getId(),
                "shpat_new", null, OP);
        backing = backing(fx);
        assertActiveShape(backing);
        assertEquals(appKey, backing.getAppKey());

        // backing 不可经 ERP 连接面误用：轮换/改状态明示拒绝
        long backingId = backing.getId();
        BizException rotate = assertThrows(BizException.class, () ->
                integrationConnectionService.rotateSecret(fx.tid(), backingId, OP));
        assertTrue(rotate.getMessage().contains("平台"), rotate.getMessage());
        BizException change = assertThrows(BizException.class, () ->
                integrationConnectionService.changeStatus(fx.tid(), backingId,
                        IntegrationConnection.Status.SUSPENDED, OP));
        assertTrue(change.getMessage().contains("平台"), change.getMessage());

        // 解绑后 DISABLED 保留凭证+审核形状（约束的第二种停用形态）
        platformConnectionService.disconnect(fx.tid(), fx.conn().getId(), OP, null);
        backing = backing(fx);
        assertEquals(IntegrationConnection.Status.DISABLED, backing.getStatus());
        assertNotNull(backing.getAppKey());
        assertNotNull(backing.getSecretCipher());
        assertNotNull(backing.getApprovedBy());
        assertNotNull(backing.getApprovedAt());

        // OAuth 回调成功路同源
        Fx fx2 = scenario();
        var start = platformConnectionService.beginAuthorization(fx2.tid(), fx2.conn().getId(), OP);
        platformConnectionService.completeAuthorization("shopify",
                fx2.conn().getShopCode(), "code-1", start.state());
        assertActiveShape(backing(fx2));

        // 未授权 backing 不可经 ERP 审核面开通（会签发可披露凭证冒充 ERP 源）
        Fx fx3 = scenario();
        BizException approve = assertThrows(BizException.class, () ->
                integrationConnectionService.approve(fx3.tid(),
                        fx3.conn().getIntegrationConnectionId(), OP));
        assertTrue(approve.getMessage().contains("平台"), approve.getMessage());
    }
}
