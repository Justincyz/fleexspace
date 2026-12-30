package com.fleexspace.integration.adapters.lingxing;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/** 领星 xlwms 开放 API 签名（研究文档 2026-12-29 §1.3）：
 *  sign = HMAC-SHA256(appSecret, appSecret + path + 字典序名值拼接 + appSecret)，小写 hex。
 *  data 内不排序（整体字符串参与）。OMS v1 签名细节待实操账号验签工具核实。 */
public final class LingxingSigner {
    private LingxingSigner() {}
    public static String sign(String appSecret, String path, Map<String, String> params) {
        StringBuilder sb = new StringBuilder(appSecret).append(path);
        new TreeMap<>(params).forEach((k, v) -> sb.append(k).append(v == null ? "" : v));
        sb.append(appSecret);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(appSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("领星签名失败", e);
        }
    }
}
