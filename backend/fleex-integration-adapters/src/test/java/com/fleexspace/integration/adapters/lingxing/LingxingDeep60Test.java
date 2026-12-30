package com.fleexspace.integration.adapters.lingxing;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 深挖六十轮：QA149 两缺陷修复。
 * D-149-01 出库单号与参考单号皆缺时不得产出 LINGXING:null 同键，
 * 明示拒绝且拒绝项经 sink 落异常队列（异常必有落点）。
 * D-149-02 call() 透传服务端/传输异常 message 前脱敏 secret。
 */
class LingxingDeep60Test {

    private static final String SECRET = "deep60-dummy-secret";

    private LingxingOmsClient client(LingxingTransport transport) {
        return new LingxingOmsClient(transport, "https://api.xlwms.com",
                new LingxingCredentials("AK-DEEP60", SECRET), () -> 1700000000L);
    }

    @Test
    void detailWithoutAnyOrderNoIsExplicitlyRejected() {
        var client = client((url, headers, body) ->
                "{\"code\":0,\"data\":{\"items\":[]}}");
        var ex = assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> client.fetchOrderDetail("x"));
        assertTrue(ex.getMessage().contains("出库单号与参考单号皆缺失"));
    }

    @Test
    void blankOrderNosAreAlsoRejectedNotNullIdentity() {
        var client = client((url, headers, body) ->
                "{\"code\":0,\"data\":{\"outboundOrderNo\":\"  \",\"referenceNo\":\"\",\"items\":[]}}");
        assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> client.fetchOrderDetail("x"));
    }

    @Test
    void pageRejectionsLandInSinkAndValidRowsStillMap() {
        String page = "{\"code\":0,\"data\":{\"records\":["
                + "{\"outboundOrderNo\":\"OBS-OK-1\",\"items\":[]},"
                + "{\"items\":[]},"
                + "{\"referenceNo\":\"REF-OK-2\",\"items\":[]},"
                + "{\"outboundOrderNo\":null,\"referenceNo\":null,\"items\":[]}"
                + "]}}";
        List<LingxingOmsClient.RejectedOrder> landed = new ArrayList<>();
        var client = new LingxingOmsClient((url, headers, body) -> page,
                "https://api.xlwms.com", new LingxingCredentials("AK", SECRET),
                () -> 1700000000L, landed::add);
        var result = client.fetchOrderPageResult(1, 20);
        assertEquals(2, result.commands().size());
        assertEquals("LINGXING:OBS-OK-1", result.commands().get(0).businessIdentityKey());
        assertEquals("LINGXING:REF-OK-2", result.commands().get(1).businessIdentityKey());
        // 两张无号单各自成拒绝项落队列，不互撞、不静默丢弃
        assertEquals(2, result.rejections().size());
        assertEquals(2, landed.size());
        assertEquals(List.of(1, 3), landed.stream().map(LingxingOmsClient.RejectedOrder::index).toList());
        assertTrue(landed.stream().allMatch(r -> r.reason().contains("皆缺失")));
    }

    @Test
    void pageWithoutSinkStillRefusesSilentlyDropping() {
        String page = "{\"code\":0,\"data\":{\"records\":[{\"items\":[]}]}}";
        var client = client((url, headers, body) -> page);
        // 无 sink 时 fetchOrderPage 不得静默吞掉无号单
        assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> client.fetchOrderPage(1, 20));
    }

    @Test
    void serverMessageEchoingSecretIsRedacted() {
        var client = client((url, headers, body) ->
                "{\"code\":401,\"message\":\"bad sign for secret " + SECRET + " retry\"}");
        var ex = assertThrows(LingxingTransport.LingxingApiException.class,
                () -> client.fetchOrderDetail("OBS-X"));
        assertFalse(ex.getMessage().contains(SECRET));
        assertTrue(ex.getMessage().contains("401"));
        assertTrue(ex.getMessage().contains("***"));
    }

    @Test
    void transportExceptionEchoingSecretIsRedacted() {
        var client = client((url, headers, body) -> {
            throw new RuntimeException("POST failed, secret=" + SECRET);
        });
        var ex = assertThrows(LingxingTransport.LingxingApiException.class,
                () -> client.fetchOrderDetail("OBS-X"));
        assertFalse(ex.getMessage().contains(SECRET));
        assertTrue(ex.getMessage().contains("***"));
    }
}
