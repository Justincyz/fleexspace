package com.fleexspace.integration.adapters.shopify;

import java.util.Map;

/**
 * Shopify HTTP 传输抽象：真实实现走 java.net.http，测试以替身注入
 * 记录请求/回放官方形态响应——骨架包不接真实平台账号，
 * 不冒充已联通（D0017 B2）。
 */
public interface ShopifyTransport {

    /** POST JSON，返回响应体原文；非 2xx 抛 ShopifyApiException。 */
    String postJson(String url, Map<String, String> headers, String jsonBody);

    class ShopifyApiException extends RuntimeException {
        public ShopifyApiException(String message) {
            super(message);
        }
    }
}
