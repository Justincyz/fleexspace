package com.fleexspace.integration.adapters.lingxing;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * QA 第 150 轮黑盒（深挖六十轮 D-149-01/02 关闭核验）：只经公开 API。
 * D-149-01 无号单明示拒绝、逐条落异常 sink、不静默吞/不互撞；
 * D-149-02 服务端/传输回显 secret 脱敏且不挂 cause。
 */
class LingxingConnectorQa150Test {

    private static final String SECRET = "qa150-dummy-secret";

    private LingxingOmsClient client(LingxingTransport t) {
        return new LingxingOmsClient(t, "https://api.xlwms.com",
                new LingxingCredentials("AK-QA150", SECRET), () -> 1700000000L);
    }

    @Test
    void multipleNumberlessRowsEachLandInSinkWithOwnIndex() {
        String page = "{\"code\":0,\"data\":{\"records\":["
                + "{\"items\":[]},"
                + "{\"outboundOrderNo\":\"OBS-QA150-OK\",\"items\":[]},"
                + "{\"outboundOrderNo\":\" \",\"referenceNo\":null,\"items\":[]},"
                + "{\"referenceNo\":\"REF-QA150\",\"items\":[]}]}}";
        List<LingxingOmsClient.RejectedOrder> sink = new ArrayList<>();
        var client = new LingxingOmsClient((u, h, b) -> page, "https://api.xlwms.com",
                new LingxingCredentials("AK-QA150", SECRET), () -> 1700000000L, sink::add);
        var result = client.fetchOrderPageResult(1, 10);
        assertEquals(2, result.commands().size(), "有号单（含仅参考单号）照常入池");
        assertEquals(2, result.rejections().size(), "两张无号单逐条拒绝，不互撞合并");
        assertEquals(List.of(0, 2),
                result.rejections().stream().map(LingxingOmsClient.RejectedOrder::index).toList());
        assertEquals(result.rejections(), sink, "拒绝项逐条落异常队列 sink");
        result.rejections().forEach(r -> assertTrue(r.reason().contains("皆缺失")));
        assertTrue(result.commands().stream()
                .noneMatch(c -> c.businessIdentityKey() == null
                        || c.businessIdentityKey().contains("null")),
                "不得再产出 LINGXING:null 同键");
        // 有 sink 时 fetchOrderPage 返回有效单，不抛、不吞拒绝（已落点）
        assertEquals(2, client.fetchOrderPage(1, 10).size());
        assertEquals(4, sink.size(), "第二次拉取拒绝再次落点");
    }

    @Test
    void withoutSinkPageWithNumberlessRowFailsLoudly() {
        String page = "{\"code\":0,\"data\":{\"records\":["
                + "{\"outboundOrderNo\":\"OBS-QA150-OK\",\"items\":[]},{\"items\":[]},{\"items\":[]}]}}";
        var ex = assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> client((u, h, b) -> page).fetchOrderPage(1, 10));
        assertTrue(ex.getMessage().contains("2 张"), "明示拒绝张数，不静默吞单");
        // 详情路同样明示拒绝
        assertThrows(LingxingTransport.LingxingMappingException.class,
                () -> client((u, h, b) -> "{\"code\":0,\"data\":{\"items\":[]}}")
                        .fetchOrderDetail("x"));
    }

    @Test
    void serverEchoedSecretRedactedEverywhere() {
        String body = "{\"code\":401,\"message\":\"bad sign " + SECRET
                + " retry " + SECRET + "\"}";
        var ex = assertThrows(LingxingTransport.LingxingApiException.class,
                () -> client((u, h, b) -> body).fetchOrderDetail("OBS-1"));
        assertFalse(ex.getMessage().contains(SECRET), "服务端回显 secret 须脱敏");
        assertTrue(ex.getMessage().contains("***"));
        assertNull(ex.getCause(), "不挂 cause 防日志回显");
    }

    @Test
    void transportEchoedSecretRedactedAndNoCause() {
        var ex = assertThrows(LingxingTransport.LingxingApiException.class,
                () -> client((u, h, b) -> {
                    throw new IllegalStateException("conn reset key=" + SECRET);
                }).fetchOrderPage(1, 10));
        assertFalse(ex.getMessage().contains(SECRET), "传输异常回显 secret 须脱敏");
        assertNull(ex.getCause());
    }
}
