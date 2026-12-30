package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.service.OrderPoolService.PushOrderCommand;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 深挖六十四轮：领星真实 HttpTransport + 增量同步调度骨架。
 * 传输：JDK HttpClient、超时、5xx/429/IO 重试退避、4xx 不重试、
 * 错误不回显响应体/请求体（防 secret 泄漏）。
 * 同步：主开关默认关、无凭证明示跳过、时间窗分页入池、
 * 页上限截断明示落异常、拒绝项经 sink 落点、窗内同键去重。
 * 不接真实账号（本地 HttpServer + 模拟器报文）。
 */
class LingxingDeep64Test {

    /** 假 Sender：环境拦截 Java 直连 TCP，重试/退避/脱敏逻辑以注入点测；
     *  JDK Sender 本身为薄封装，真实联通待实操账号。 */
    private HttpLingxingTransport transport(List<Duration> sleeps, AtomicInteger hits,
                                            int... statuses) {
        return new HttpLingxingTransport(Duration.ofSeconds(2), Duration.ofSeconds(5),
                3, Duration.ofMillis(100), d -> sleeps.add(d),
                (url, headers, body) -> {
                    int i = hits.getAndIncrement();
                    int status = statuses[Math.min(i, statuses.length - 1)];
                    return new HttpLingxingTransport.RawResponse(status,
                            status == 200 ? "{\"code\":0,\"data\":{}}"
                                    : "echo-secret-DO-NOT-LEAK");
                });
    }

    @Test
    void httpTransportRetries5xxWithBackoffThenSucceeds() {
        AtomicInteger hits = new AtomicInteger();
        List<Duration> sleeps = new ArrayList<>();
        String resp = transport(sleeps, hits, 500, 502, 200).postJson(
                "https://api.xlwms.com/openapi/v1/x",
                Map.of("Content-Type", "application/json"), "{\"sign\":\"abc\"}");
        assertTrue(resp.contains("\"code\":0"));
        assertEquals(3, hits.get());
        assertEquals(List.of(Duration.ofMillis(100), Duration.ofMillis(200)), sleeps);
    }

    @Test
    void httpTransportDoesNotRetry4xxAndErrorNeverEchoesBody() {
        AtomicInteger hits = new AtomicInteger();
        var ex = assertThrows(LingxingTransport.LingxingApiException.class, () ->
                transport(new ArrayList<>(), hits, 401).postJson(
                        "https://api.xlwms.com/x", Map.of(),
                        "{\"appSecret\":\"DO-NOT-LEAK\"}"));
        assertEquals(1, hits.get());
        assertTrue(ex.getMessage().contains("401"));
        assertFalse(ex.getMessage().contains("DO-NOT-LEAK"));
    }

    @Test
    void httpTransportExhaustsRetriesOnPersistent429() {
        AtomicInteger hits = new AtomicInteger();
        List<Duration> sleeps = new ArrayList<>();
        var ex = assertThrows(LingxingTransport.LingxingApiException.class, () ->
                transport(sleeps, hits, 429).postJson(
                        "https://api.xlwms.com/x", Map.of(), "{}"));
        assertEquals(3, hits.get());
        assertEquals(2, sleeps.size());
        assertFalse(ex.getMessage().contains("DO-NOT-LEAK"));
    }

    @Test
    void httpTransportRetriesIoFailure() {
        AtomicInteger hits = new AtomicInteger();
        var t = new HttpLingxingTransport(Duration.ofSeconds(2), Duration.ofSeconds(5),
                2, Duration.ofMillis(100), d -> {},
                (url, headers, body) -> {
                    if (hits.incrementAndGet() == 1) {
                        throw new IOException("connect reset DO-NOT-LEAK");
                    }
                    return new HttpLingxingTransport.RawResponse(200, "{\"code\":0}");
                });
        assertTrue(t.postJson("https://api.xlwms.com/x", Map.of(), "{}").contains("code"));
        assertEquals(2, hits.get());
    }

    // ---- 同步调度骨架 ----

    private LingxingSyncService sync(boolean enabled, Optional<LingxingCredentials> creds,
                                     LingxingTransport transport, int pageSize, int maxPages,
                                     List<PushOrderCommand> pushed, List<String> exceptions) {
        return new LingxingSyncService(
                new LingxingSyncService.Config(enabled, "https://api.xlwms.com", pageSize, maxPages),
                () -> creds, transport, () -> 1700000000L,
                cmd -> { pushed.add(cmd); return false; },
                exceptions::add);
    }

    @Test
    void syncSkipsExplicitlyWhenMasterSwitchOff() {
        List<PushOrderCommand> pushed = new ArrayList<>();
        var r = sync(false, Optional.of(new LingxingCredentials("AK", "SK")),
                (u, h, b) -> { throw new AssertionError("开关关不得调用"); },
                2, 5, pushed, new ArrayList<>())
                .runOnce(Instant.ofEpochSecond(1000), Instant.ofEpochSecond(2000));
        assertEquals(LingxingSyncService.Outcome.SKIPPED_DISABLED, r.outcome());
        assertTrue(pushed.isEmpty());
    }

    @Test
    void syncSkipsExplicitlyWithoutCredentialsNoThrow() {
        var r = sync(true, Optional.empty(),
                (u, h, b) -> { throw new AssertionError("无凭证不得调用"); },
                2, 5, new ArrayList<>(), new ArrayList<>())
                .runOnce(Instant.ofEpochSecond(1000), Instant.ofEpochSecond(2000));
        assertEquals(LingxingSyncService.Outcome.SKIPPED_NO_CREDENTIALS, r.outcome());
    }

    @Test
    void syncPagesTimeWindowIntoPoolDedupesAndLandsRejections() {
        // 页1 满页(2)含1无号单拒绝；页2 不满(1)且与页1同键去重
        AtomicInteger page = new AtomicInteger();
        List<String> bodies = new ArrayList<>();
        LingxingTransport t = (url, headers, body) -> {
            bodies.add(body);
            return page.incrementAndGet() == 1
                    ? "{\"code\":0,\"data\":{\"records\":["
                      + "{\"outboundOrderNo\":\"OBS-1\",\"items\":[]},{\"items\":[]}]}}"
                    : "{\"code\":0,\"data\":{\"records\":["
                      + "{\"outboundOrderNo\":\"OBS-1\",\"items\":[]}]}}";
        };
        List<PushOrderCommand> pushed = new ArrayList<>();
        List<String> exceptions = new ArrayList<>();
        var r = sync(true, Optional.of(new LingxingCredentials("AK", "SK")),
                t, 2, 5, pushed, exceptions)
                .runOnce(Instant.ofEpochSecond(1000), Instant.ofEpochSecond(2000));
        assertEquals(LingxingSyncService.Outcome.COMPLETED, r.outcome());
        assertEquals(2, r.pages());
        assertEquals(1, r.pushed());
        assertEquals(1, r.duplicatesInWindow());
        assertEquals(1, r.rejected());
        assertEquals(1, pushed.size());
        assertEquals(1, exceptions.size());
        assertTrue(exceptions.get(0).contains("皆缺失"));
        // 时间窗参数入请求 data（startTime/endTime 秒级，字段名待实操核实登记）
        assertTrue(bodies.get(0).contains("1000") && bodies.get(0).contains("2000"));
        assertFalse(bodies.get(0).contains("SK\""), "请求体不得含明文 secret");
    }

    @Test
    void syncPageCapTruncationIsExplicitAndLandsException() {
        LingxingTransport t = (url, headers, body) ->
                "{\"code\":0,\"data\":{\"records\":[{\"outboundOrderNo\":\"OBS-"
                        + System.nanoTime() + "\",\"items\":[]}]}}";
        List<String> exceptions = new ArrayList<>();
        var r = sync(true, Optional.of(new LingxingCredentials("AK", "SK")),
                t, 1, 2, new ArrayList<>(), exceptions)
                .runOnce(Instant.ofEpochSecond(1000), Instant.ofEpochSecond(2000));
        assertEquals(LingxingSyncService.Outcome.TRUNCATED_PAGE_CAP, r.outcome());
        assertEquals(2, r.pages());
        assertTrue(exceptions.stream().anyMatch(e -> e.contains("页上限")));
    }
}
