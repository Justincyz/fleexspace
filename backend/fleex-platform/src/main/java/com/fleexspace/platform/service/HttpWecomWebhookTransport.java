package com.fleexspace.platform.service;

import com.fleexspace.common.security.OutboundUrlGuard;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * webhook 传输真实实现（JDK HttpClient）：超时连接 5s / 请求 10s。
 * 注意 D0011 口径：该接口 HTTP 恒回 200，HTTP 状态只判传输层可达性，业务成败由调用方解析 errcode。
 * 本类不记录 webhook 地址（key 即凭证，不入日志）。
 */
@Component
public class HttpWecomWebhookTransport implements WecomWebhookTransport {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Override
    public String post(String webhookUrl, String jsonBody) {
        // 深挖四十三轮：发送期 DNS 复检防 rebinding（存量规则亦覆盖）
        OutboundUrlGuard.assertResolvablePublic(webhookUrl, "webhook 地址");
        HttpRequest request = HttpRequest.newBuilder(URI.create(webhookUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new WebhookTransportException("webhook 推送 HTTP 状态异常: " + response.statusCode());
            }
            return response.body();
        } catch (IOException e) {
            throw new WebhookTransportException("webhook 推送传输失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WebhookTransportException("webhook 推送被中断", e);
        }
    }
}
