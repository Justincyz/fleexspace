package com.fleexspace.integration.adapters.lingxing;

import java.util.Map;

/** 领星 HTTP 传输抽象：真实实现走 java.net.http，测试以模拟器回放 dummy 报文。
 *  骨架不接真实账号，不冒充已联通。 */
public interface LingxingTransport {
    String postJson(String url, Map<String, String> headers, String jsonBody);

    class LingxingApiException extends RuntimeException {
        public LingxingApiException(String message) { super(message); }
    }

    /** 映射拒绝（深挖六十轮 D-149-01）：单据缺业务身份键等不可入池情形
     *  明示拒绝，调用方须落异常队列（异常必有落点），不得静默同键/丢弃。 */
    class LingxingMappingException extends RuntimeException {
        public LingxingMappingException(String message) { super(message); }
    }
}
