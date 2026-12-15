package com.fleexspace.integration.adapters.ebay;

import java.util.Map;

/**
 * eBay HTTP 传输抽象：真实实现走 java.net.http，测试以替身注入
 * 记录请求/回放响应——开发者申请未启动期不接真实平台账号，
 * 不冒充已联通（D0017 B2）。
 */
public interface EbayTransport {

    /** 发起请求返回响应体原文；非 2xx 抛 EbayApiException。 */
    String request(String method, String url, Map<String, String> headers,
                   String body, String contentType);

    class EbayApiException extends RuntimeException {
        public EbayApiException(String message) {
            super(message);
        }
    }
}
