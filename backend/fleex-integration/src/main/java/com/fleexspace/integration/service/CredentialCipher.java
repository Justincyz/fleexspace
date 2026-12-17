package com.fleexspace.integration.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 连接凭证保险库接口的一期实现（架构设计 §2.9）：secret 以 AES-256-GCM 加密落库，
 * 明文仅在开通/轮换时出现一次；签名算法隔离在本组件（HMAC-SHA256），
 * 管道层与核心域不接触明文密钥、不拼签名串。
 *
 * <p>密钥来自配置 fleex.integration.credential-key（base64 32 字节，环境变量注入）。
 * 未配置时使用开发占位密钥并告警——生产部署必须注入真实密钥（部署口径登记），
 * 占位密钥加密的存量凭证在换钥后需轮换。未来接外部保险库只替换本组件。
 */
@Component
public class CredentialCipher {

    private static final Logger log = LoggerFactory.getLogger(CredentialCipher.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    /**
     * 开发占位密钥（仅未配置时）：生产必须经环境变量注入，见类注释。
     * 公开常量供 prod 启动校验（ProdProfileStartupValidator）比对拒绝，
     * 占位值本身非秘密（源码公开），真实密钥永不入代码。
     */
    public static final String DEV_PLACEHOLDER_KEY_B64 =
            "ZmxlZXhEZXZQbGFjZWhvbGRlcktleURvTm90VXNlMDA=";

    private final SecretKeySpec key;

    public CredentialCipher(
            @Value("${fleex.integration.credential-key:}") String configuredKeyB64) {
        String keyB64 = configuredKeyB64 == null || configuredKeyB64.isBlank()
                ? DEV_PLACEHOLDER_KEY_B64 : configuredKeyB64.trim();
        if (DEV_PLACEHOLDER_KEY_B64.equals(keyB64)) {
            log.warn("fleex.integration.credential-key 未配置：连接凭证使用开发占位密钥加密，"
                    + "生产部署必须注入真实密钥");
        }
        byte[] keyBytes = Base64.getDecoder().decode(keyB64);
        if (keyBytes.length != 32) {
            throw new IllegalStateException("fleex.integration.credential-key 须为 base64 编码的 32 字节密钥");
        }
        this.key = new SecretKeySpec(keyBytes, "AES");
    }

    public String encrypt(String plaintext) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] joined = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, joined, 0, iv.length);
            System.arraycopy(ct, 0, joined, iv.length, ct.length);
            return Base64.getEncoder().encodeToString(joined);
        } catch (Exception e) {
            throw new IllegalStateException("凭证加密失败", e);
        }
    }

    public String decrypt(String cipherB64) {
        try {
            byte[] joined = Base64.getDecoder().decode(cipherB64);
            byte[] iv = new byte[12];
            System.arraycopy(joined, 0, iv, 0, iv.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(joined, iv.length, joined.length - iv.length),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("凭证解密失败（密钥不匹配或数据损坏）", e);
        }
    }

    /** 生成新 secret（32 字节随机，base64url）。 */
    public static String newSecret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** 生成 appKey：前缀 + 16 字节随机 hex。 */
    public static String newAppKey() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return "fxk_" + HexFormat.of().formatHex(bytes);
    }

    /** HMAC-SHA256 签名（hex）：签名串 = timestamp + "." + body。 */
    public static String sign(String secret, String timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(
                    mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("签名失败", e);
        }
    }

    /** 常量时间比较（防时序侧信道）。 */
    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    /** 载荷指纹 SHA-256（hex）：同键内容变更检出。 */
    public static String fingerprint(String payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("指纹计算失败", e);
        }
    }
}
