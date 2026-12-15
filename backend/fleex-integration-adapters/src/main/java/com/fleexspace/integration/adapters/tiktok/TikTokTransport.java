package com.fleexspace.integration.adapters.tiktok;

import java.util.Map;

/**
 * TikTok Shop HTTP 传输抽象：真实实现走 java.net.http，测试以替身
 * 注入记录请求/回放转述形态响应——应用申请搁置期不接真实平台
 * 账号，不冒充已联通（D0017 B2）。
 */
public interface TikTokTransport {

    /** 发起请求返回响应体原文；非 2xx 抛 TikTokApiException。 */
    String request(String method, String url, Map<String, String> headers, String jsonBody);

    class TikTokApiException extends RuntimeException {
        public TikTokApiException(String message) {
            super(message);
        }
    }
}
