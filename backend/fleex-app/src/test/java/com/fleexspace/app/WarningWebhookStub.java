package com.fleexspace.app;

import com.fleexspace.platform.service.WebhookTransportException;
import com.fleexspace.platform.service.WecomWebhookTransport;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 预警 webhook 传输桩（测试共用）：以 @Primary 覆盖真实 HttpWecomWebhookTransport，
 * 记录每次调用的请求体（断言聚合/截断用），响应体可编程（errcode 判定用）。
 * 注意：桩只记录请求体与次数，永不记录 webhook 地址（key 即凭证，测试亦然）。
 */
public final class WarningWebhookStub {

    private WarningWebhookStub() {
    }

    public static class StubTransport implements WecomWebhookTransport {

        public final AtomicInteger calls = new AtomicInteger();
        public final List<String> bodies = new CopyOnWriteArrayList<>();
        public volatile String responseBody = "{\"errcode\":0,\"errmsg\":\"ok\"}";
        public volatile WebhookTransportException toThrow;

        @Override
        public String post(String webhookUrl, String jsonBody) {
            calls.incrementAndGet();
            bodies.add(jsonBody);
            if (toThrow != null) {
                throw toThrow;
            }
            return responseBody;
        }

        public void reset() {
            calls.set(0);
            bodies.clear();
            responseBody = "{\"errcode\":0,\"errmsg\":\"ok\"}";
            toThrow = null;
        }
    }

    @TestConfiguration
    public static class Config {

        @Bean
        @Primary
        public StubTransport stubWecomTransport() {
            return new StubTransport();
        }
    }
}
