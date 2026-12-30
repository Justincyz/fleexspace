package com.fleexspace.integration.adapters.lingxing;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * 领星真实 HTTP 传输（深挖六十四轮）：JDK HttpClient。
 * 连接/请求超时可配；429/5xx/IO 失败指数退避重试（只读拉取接口幂等，
 * 重试安全），其余 4xx 不重试。错误信息只含状态码/异常类型，
 * 永不回显请求体/响应体/header，防 secret 经日志泄漏（D-149-02 纵深）。
 * 本类不持有凭证；签名在 LingxingOmsClient 完成。不接真实账号验证前
 * 不冒充已联通（SIM ≠ 真实联通，真实联通待实操账号）。
 */
public class HttpLingxingTransport implements LingxingTransport {

    /** 退避睡眠抽象：生产 Thread.sleep，测试注入记录器免真等。 */
    @FunctionalInterface
    public interface Sleeper { void sleep(Duration d) throws InterruptedException; }

    /** 原始响应（状态码+体）；体只在 2xx 时上交客户端解析，错误路径不回显。 */
    public record RawResponse(int status, String body) {}

    /** 发送注入点：生产 JDK HttpClient 薄封装，测试假实现测重试逻辑。 */
    @FunctionalInterface
    public interface Sender {
        RawResponse send(String url, Map<String, String> headers, String jsonBody)
                throws IOException, InterruptedException;
    }

    private final Sender sender;
    private final int maxAttempts;
    private final Duration baseBackoff;
    private final Sleeper sleeper;

    public HttpLingxingTransport(Duration connectTimeout, Duration requestTimeout,
                                 int maxAttempts, Duration baseBackoff, Sleeper sleeper) {
        this(connectTimeout, requestTimeout, maxAttempts, baseBackoff, sleeper,
                jdkSender(connectTimeout, requestTimeout));
    }

    public HttpLingxingTransport(Duration connectTimeout, Duration requestTimeout,
                                 int maxAttempts, Duration baseBackoff, Sleeper sleeper,
                                 Sender sender) {
        this.sender = sender;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.baseBackoff = baseBackoff;
        this.sleeper = sleeper;
    }

    private static Sender jdkSender(Duration connectTimeout, Duration requestTimeout) {
        // 显式直连：不继承环境代理（部署机直连 api.xlwms.com；
        // 环境代理会拦截/改写请求且可能留痕签名体）。
        HttpClient client = HttpClient.newBuilder().connectTimeout(connectTimeout)
                .version(HttpClient.Version.HTTP_1_1)
                .proxy(HttpClient.Builder.NO_PROXY).build();
        return (url, headers, jsonBody) -> {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                    .timeout(requestTimeout)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
            headers.forEach(b::header);
            HttpResponse<String> resp = client.send(b.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new RawResponse(resp.statusCode(), resp.body());
        };
    }

    /** 生产默认：连接 5s / 请求 30s / 3 次尝试 / 退避基数 500ms。 */
    public static HttpLingxingTransport production() {
        return new HttpLingxingTransport(Duration.ofSeconds(5), Duration.ofSeconds(30),
                3, Duration.ofMillis(500), d -> Thread.sleep(d.toMillis()));
    }

    @Override
    public String postJson(String url, Map<String, String> headers, String jsonBody) {
        String lastFailure = "未知失败";
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                RawResponse resp = sender.send(url, headers, jsonBody);
                int status = resp.status();
                if (status >= 200 && status < 300) {
                    return resp.body();
                }
                lastFailure = "HTTP " + status;
                if (status != 429 && status < 500) {
                    throw new LingxingApiException("领星 API 调用失败: " + lastFailure);
                }
            } catch (IOException e) {
                lastFailure = "IO " + e.getClass().getSimpleName();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LingxingApiException("领星 API 调用被中断");
            }
            if (attempt < maxAttempts) {
                backoff(attempt);
            }
        }
        throw new LingxingApiException("领星 API 调用失败（重试 " + maxAttempts
                + " 次）: " + lastFailure);
    }

    private void backoff(int attempt) {
        try {
            sleeper.sleep(baseBackoff.multipliedBy(1L << (attempt - 1)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LingxingApiException("领星 API 调用被中断");
        }
    }
}
