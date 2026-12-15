package com.fleexspace.integration.adapters.temu;

/**
 * Temu HTTP 传输抽象：真实实现走 java.net.http，测试以替身注入
 * 记录请求/回放转述形态响应——Partner Platform 申请未启动，
 * 不接真实平台账号，不冒充已联通（D0017 B2）。
 * Temu 全部方法经区域 router 单端点 POST（官方方法页实证公共
 * 参数形态，调研 route1 §6），故传输面只有 URL + JSON 体。
 */
public interface TemuTransport {

    /** POST router 返回响应体原文；非 2xx 抛 TemuApiException。 */
    String request(String url, String jsonBody);

    class TemuApiException extends RuntimeException {
        public TemuApiException(String message) {
            super(message);
        }
    }
}
