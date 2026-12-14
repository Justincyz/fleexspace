package com.fleexspace.integration;

import com.fleexspace.integration.service.CredentialCipher;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 凭证保险库一期实现：AES-GCM 往返、HMAC 签名、指纹与常量时间比较。 */
class CredentialCipherTest {

    private final CredentialCipher cipher = new CredentialCipher("");

    @Test
    void encryptDecryptRoundTripAndCiphertextDiffers() {
        String secret = CredentialCipher.newSecret();
        String encrypted = cipher.encrypt(secret);
        assertNotEquals(secret, encrypted);
        assertEquals(secret, cipher.decrypt(encrypted));
        // 同明文两次加密密文不同（随机 IV）
        assertNotEquals(encrypted, cipher.encrypt(secret));
    }

    @Test
    void configuredKeyMustBe32Bytes() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);
        assertThrows(IllegalStateException.class, () -> new CredentialCipher(shortKey));
        String okKey = Base64.getEncoder().encodeToString(new byte[32]);
        CredentialCipher custom = new CredentialCipher(okKey);
        assertEquals("s3cret", custom.decrypt(custom.encrypt("s3cret")));
    }

    @Test
    void signIsDeterministicAndBodySensitive() {
        String sig = CredentialCipher.sign("secret", "1700000000", "{\"a\":1}");
        assertEquals(sig, CredentialCipher.sign("secret", "1700000000", "{\"a\":1}"));
        assertNotEquals(sig, CredentialCipher.sign("secret", "1700000000", "{\"a\":2}"));
        assertNotEquals(sig, CredentialCipher.sign("other", "1700000000", "{\"a\":1}"));
        assertEquals(64, sig.length());
    }

    @Test
    void fingerprintAndConstantTimeEquals() {
        assertEquals(CredentialCipher.fingerprint("x"), CredentialCipher.fingerprint("x"));
        assertNotEquals(CredentialCipher.fingerprint("x"), CredentialCipher.fingerprint("y"));
        assertTrue(CredentialCipher.constantTimeEquals("abc", "abc"));
        assertFalse(CredentialCipher.constantTimeEquals("abc", "abd"));
        assertFalse(CredentialCipher.constantTimeEquals(null, "abc"));
        assertTrue(CredentialCipher.newAppKey().startsWith("fxk_"));
    }
}
