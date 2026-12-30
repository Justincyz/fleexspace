package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.service.CredentialCipher;
import com.fleexspace.integration.service.OrderPoolService.PushOrderCommand;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 深挖五十九轮：领星 OMS API v1 连接器骨架（报文级模拟，dummy 数据）。 */
class LingxingConnectorTest {

    @Test
    void signerIsDeterministicAndOrderIndependent() {
        String a = LingxingSigner.sign("dummy-secret", "/openapi/v1/outboundOrder/detail",
                Map.of("appKey", "AK1", "reqTime", "1700000000", "data", "{\"outboundOrderNo\":\"OBS1\"}"));
        String b = LingxingSigner.sign("dummy-secret", "/openapi/v1/outboundOrder/detail",
                Map.of("data", "{\"outboundOrderNo\":\"OBS1\"}", "reqTime", "1700000000", "appKey", "AK1"));
        assertEquals(a, b);
        assertEquals(64, a.length());
        assertNotEquals(a, LingxingSigner.sign("other-secret", "/openapi/v1/outboundOrder/detail",
                Map.of("appKey", "AK1", "reqTime", "1700000000", "data", "{\"outboundOrderNo\":\"OBS1\"}")));
    }

    @Test
    void credentialsEncryptedAndNeverEchoed() {
        CredentialCipher cipher = new CredentialCipher("");
        LingxingCredentialStore store = new LingxingCredentialStore(cipher);
        var sealed = store.seal("AK-DUMMY", "dummy-secret-value");
        assertFalse(sealed.appSecretCipher().contains("dummy-secret-value"));
        assertFalse(sealed.toString().contains("dummy-secret-value"));
        assertEquals("dummy-secret-value", store.open(sealed).appSecret());
    }

    @Test
    void simulatorDetailMapsToOrderPoolCommandWithIdentityKey() {
        var transport = new SimulatedLingxingTransport();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("AK-DUMMY", "dummy-secret"), () -> 1700000000L);
        PushOrderCommand cmd = client.fetchOrderDetail("OBS-DUMMY-1");
        assertEquals("OBS-DUMMY-1", cmd.externalOrderNo());
        assertEquals("LINGXING:OBS-DUMMY-1", cmd.businessIdentityKey());
        assertEquals("REF-DUMMY-1", cmd.platformOrderNo());
        assertEquals(1, cmd.lines().size());
        assertEquals("SKU-DUMMY", cmd.lines().get(0).externalSku());
        assertEquals(2, cmd.lines().get(0).qty());
        // 请求已签名且不含明文 secret
        assertTrue(transport.lastBody().contains("\"sign\""));
        assertFalse(transport.lastBody().contains("dummy-secret"));
        assertTrue(transport.lastUrl().endsWith("/openapi/v1/outboundOrder/detail"));
    }

    @Test
    void pageFetchMapsEachRowAndIsIdempotentByIdentity() {
        var client = new LingxingOmsClient(new SimulatedLingxingTransport(),
                "https://api.xlwms.com", new LingxingCredentials("AK", "s"), () -> 1700000000L);
        var page = client.fetchOrderPage(1, 20);
        assertEquals(2, page.size());
        assertNotEquals(page.get(0).businessIdentityKey(), page.get(1).businessIdentityKey());
    }

    @Test
    void apiErrorSurfacesWithoutSecret() {
        LingxingTransport failing = (url, headers, body) ->
                "{\"code\":401,\"message\":\"invalid sign\"}";
        var client = new LingxingOmsClient(failing, "https://api.xlwms.com",
                new LingxingCredentials("AK", "topsecret"), () -> 1700000000L);
        var ex = assertThrows(LingxingTransport.LingxingApiException.class,
                () -> client.fetchOrderDetail("OBS-X"));
        assertFalse(ex.getMessage().contains("topsecret"));
    }
}
