package com.fleexspace.integration.adapters.temu;

import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Temu 真实 HTTP 传输（联通后启用；申请未启动期测试不调用）。 */
@Component
public class HttpTemuTransport implements TemuTransport {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    @Override
    public String request(String url, String jsonBody) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        try {
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new TemuApiException("Temu API HTTP " + response.statusCode()
                        + ": " + truncate(response.body()));
            }
            return response.body();
        } catch (TemuApiException e) {
            throw e;
        } catch (Exception e) {
            throw new TemuApiException("Temu API 调用失败: " + e.getMessage());
        }
    }

    private static String truncate(String s) {
        return s == null ? "" : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
