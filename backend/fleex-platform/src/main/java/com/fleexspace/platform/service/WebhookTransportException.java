package com.fleexspace.platform.service;

/** webhook 传输层失败（网络不可达/超时/HTTP 非 2xx）。消息文本不得包含 webhook 地址（key 即凭证）。 */
public class WebhookTransportException extends RuntimeException {

    public WebhookTransportException(String message) {
        super(message);
    }

    public WebhookTransportException(String message, Throwable cause) {
        super(message, cause);
    }
}
