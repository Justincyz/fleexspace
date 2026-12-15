package com.fleexspace.integration.adapters.shopline;

import java.util.Map;

/**
 * Shopline HTTP 传输抽象：真实实现走 java.net.http，测试以替身
 * 注入记录请求/回放同构形态响应——Partner Portal 申请未启动，
 * 不接真实店铺，不冒充已联通（D0017 B2）。
 */
public interface ShoplineTransport {

    /** 发起请求返回响应体原文；非 2xx 抛 ShoplineApiException。 */
    String request(String method, String url, Map<String, String> headers,
                   String jsonBody);

    class ShoplineApiException extends RuntimeException {
        public ShoplineApiException(String message) {
            super(message);
        }
    }
}
