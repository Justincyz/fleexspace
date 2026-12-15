package com.fleexspace.integration.adapters.walmart;

import java.util.Map;

/**
 * Walmart Marketplace HTTP 传输抽象：真实实现走 java.net.http，测试以
 * 替身注入记录请求/回放响应——未接真实卖家账号期不冒充已联通
 * （D0017 B2）。
 */
public interface WalmartTransport {

    /** 发起请求返回响应体原文；非 2xx 抛 WalmartApiException。 */
    String request(String method, String url, Map<String, String> headers,
                   String body, String contentType);

    class WalmartApiException extends RuntimeException {
        public WalmartApiException(String message) {
            super(message);
        }
    }
}
