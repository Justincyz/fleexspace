package com.fleexspace.integration.adapters.tiktok;

import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** TikTok Shop 真实 HTTP 传输（联通后启用；申请搁置期测试不调用）。 */
@Component
public class HttpTikTokTransport implements TikTokTransport {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    @Override
    public String request(String method, String url, Map<String, String> headers,
                          String jsonBody) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .method(method, jsonBody == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(jsonBody));
        headers.forEach(builder::header);
        try {
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new TikTokApiException("TikTok Shop API HTTP " + response.statusCode()
                        + ": " + truncate(response.body()));
            }
            return response.body();
        } catch (TikTokApiException e) {
            throw e;
        } catch (Exception e) {
            throw new TikTokApiException("TikTok Shop API 调用失败: " + e.getMessage());
        }
    }

    private static String truncate(String s) {
        return s == null ? "" : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
