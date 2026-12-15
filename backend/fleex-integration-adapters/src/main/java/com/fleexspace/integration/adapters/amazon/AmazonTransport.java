package com.fleexspace.integration.adapters.amazon;

import java.util.Map;

/**
 * Amazon SP-API HTTP 传输抽象：真实实现走 java.net.http，测试以
 * 替身注入记录请求/回放响应——Solution Provider 审核未启动期
 * 不接真实卖家账号，不冒充已联通（D0017 B2）。
 */
public interface AmazonTransport {

    /** 发起请求返回响应体原文；非 2xx 抛 AmazonApiException。 */
    String request(String method, String url, Map<String, String> headers,
                   String body, String contentType);

    class AmazonApiException extends RuntimeException {
        public AmazonApiException(String message) {
            super(message);
        }
    }
}
