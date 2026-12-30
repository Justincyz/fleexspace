package com.fleexspace.integration.adapters.lingxing;

/** 领星 OMS 客户级凭证（明文仅内存短暂持有，toString 永不回显 secret）。 */
public record LingxingCredentials(String appKey, String appSecret) {
    @Override public String toString() {
        return "LingxingCredentials[appKey=" + appKey + ", appSecret=***]";
    }
}
