package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.service.CredentialCipher;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * QA 第 149 轮黑盒（深挖五十九轮领星连接器骨架）：只经公开 API 核验，
 * 不复用实现方用例口径。签名确定性与逐项篡改拒绝（签名必变）、
 * 凭证密文/视图不回显、模拟器与错误路径不泄 secret、映射身份键回落。
 */
class LingxingConnectorQa149Test {

    private static final String SECRET = "qa149-dummy-secret";
    private static final String PATH = "/openapi/v1/outboundOrder/detail";

    private static Map<String, String> params() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("appKey", "AK-QA149");
        p.put("reqTime", "1700000000");
        p.put("data", "{\"outboundOrderNo\":\"OBS-QA149\"}");
        return p;
    }

    @Test
    void signatureDeterministicAndEveryTamperChangesIt() {
        String base = LingxingSigner.sign(SECRET, PATH, params());
        assertEquals(base, LingxingSigner.sign(SECRET, PATH, params()), "同输入签名须确定");
        assertTrue(base.matches("[0-9a-f]{64}"), "小写 hex 64 位");
        assertFalse(base.contains(SECRET));

        Map<String, String> tamperedData = params();
        tamperedData.put("data", "{\"outboundOrderNo\":\"OBS-OTHER\"}");
        assertNotEquals(base, LingxingSigner.sign(SECRET, PATH, tamperedData), "篡改 data 签名必变");

        Map<String, String> tamperedTime = params();
        tamperedTime.put("reqTime", "1700000001");
        assertNotEquals(base, LingxingSigner.sign(SECRET, PATH, tamperedTime), "篡改 reqTime 签名必变");

        Map<String, String> tamperedKey = params();
        tamperedKey.put("appKey", "AK-OTHER");
        assertNotEquals(base, LingxingSigner.sign(SECRET, PATH, tamperedKey), "篡改 appKey 签名必变");

        assertNotEquals(base, LingxingSigner.sign(SECRET, "/openapi/v1/outboundOrder/page", params()),
                "篡改 path 签名必变");
        assertNotEquals(base, LingxingSigner.sign("qa149-other-secret", PATH, params()),
                "换 secret 签名必变");
        Map<String, String> extra = params();
        extra.put("extra", "x");
        assertNotEquals(base, LingxingSigner.sign(SECRET, PATH, extra), "增参数签名必变");
    }

    @Test
    void credentialsNeverEchoedAndCipherTamperRejected() {
        var store = new LingxingCredentialStore(new CredentialCipher(""));
        var sealed1 = store.seal("AK-QA149", SECRET);
        var sealed2 = store.seal("AK-QA149", SECRET);
        assertFalse(sealed1.appSecretCipher().contains(SECRET));
        assertFalse(sealed1.toString().contains(SECRET));
        assertFalse(sealed1.toString().contains(sealed1.appSecretCipher()), "视图连密文也不回显");
        assertNotEquals(sealed1.appSecretCipher(), sealed2.appSecretCipher(),
                "随机 IV：同明文两次密文须不同");
        assertEquals(SECRET, store.open(sealed1).appSecret());
        assertFalse(store.open(sealed1).toString().contains(SECRET));

        String cipher = sealed1.appSecretCipher();
        String tampered = (cipher.charAt(0) == 'A' ? 'B' : 'A') + cipher.substring(1);
        var ex = assertThrows(IllegalStateException.class,
                () -> store.open(new LingxingCredentialStore.Sealed("AK-QA149", tampered)));
        assertFalse(ex.getMessage().contains(SECRET), "解密失败信息不泄 secret");
    }

    @Test
    void simulatorAndErrorPathsDoNotLeakSecret() {
        var transport = new SimulatedLingxingTransport();
        var client = new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("AK-QA149", SECRET), () -> 1700000000L);
        var cmd = client.fetchOrderDetail("OBS-DUMMY-1");
        assertEquals("LINGXING:OBS-DUMMY-1", cmd.businessIdentityKey());
        assertFalse(transport.lastBody().contains(SECRET), "请求体不含明文 secret");
        assertTrue(transport.lastBody().contains("\"sign\""));

        // 未知路径：模拟器回 404 信封，客户端明示错误且不泄 secret。
        var unknown = new LingxingOmsClient(
                (url, headers, body) -> new SimulatedLingxingTransport()
                        .postJson("https://api.xlwms.com/openapi/v1/unknown", headers, body),
                "https://api.xlwms.com", new LingxingCredentials("AK-QA149", SECRET),
                () -> 1700000000L);
        var ex1 = assertThrows(LingxingTransport.LingxingApiException.class,
                () -> unknown.fetchOrderDetail("OBS-X"));
        assertTrue(ex1.getMessage().contains("404"));
        assertFalse(ex1.getMessage().contains(SECRET));

        // 传输层异常：信息透传但不含 secret（异常本身未携带时）。
        var broken = new LingxingOmsClient(
                (url, headers, body) -> { throw new RuntimeException("connect timeout"); },
                "https://api.xlwms.com", new LingxingCredentials("AK-QA149", SECRET),
                () -> 1700000000L);
        var ex2 = assertThrows(LingxingTransport.LingxingApiException.class,
                () -> broken.fetchOrderDetail("OBS-X"));
        assertFalse(ex2.getMessage().contains(SECRET));

        // 非 JSON 响应：解析失败明示，不泄 secret。
        var garbage = new LingxingOmsClient(
                (url, headers, body) -> "<html>bad gateway</html>",
                "https://api.xlwms.com", new LingxingCredentials("AK-QA149", SECRET),
                () -> 1700000000L);
        var ex3 = assertThrows(LingxingTransport.LingxingApiException.class,
                () -> garbage.fetchOrderDetail("OBS-X"));
        assertFalse(ex3.getMessage().contains(SECRET));
    }

    @Test
    void identityFallsBackToReferenceNoAndPageRepeatIsStable() {
        LingxingTransport refOnly = (url, headers, body) ->
                "{\"code\":0,\"data\":{\"referenceNo\":\"REF-QA149\",\"items\":[]}}";
        var client = new LingxingOmsClient(refOnly, "https://api.xlwms.com",
                new LingxingCredentials("AK", SECRET), () -> 1700000000L);
        assertEquals("LINGXING:REF-QA149", client.fetchOrderDetail("x").businessIdentityKey());

        // 同页重复拉取：身份键集合稳定（幂等去重的输入侧前提）。
        var pageClient = new LingxingOmsClient(new SimulatedLingxingTransport(),
                "https://api.xlwms.com", new LingxingCredentials("AK", SECRET),
                () -> 1700000000L);
        var first = pageClient.fetchOrderPage(1, 20);
        var second = pageClient.fetchOrderPage(1, 20);
        assertEquals(first.stream().map(c -> c.businessIdentityKey()).toList(),
                second.stream().map(c -> c.businessIdentityKey()).toList());
    }
}
