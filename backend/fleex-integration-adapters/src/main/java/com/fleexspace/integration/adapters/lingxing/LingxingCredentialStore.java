package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.service.CredentialCipher;

/** 凭证加密存储：appSecret 以 AES-256-GCM 密文落库（复用 CredentialCipher），
 *  视图/toString 不回显明文。真实凭证经安全填写入保险库，不入代码库。 */
public class LingxingCredentialStore {

    public record Sealed(String appKey, String appSecretCipher) {
        @Override public String toString() {
            return "Sealed[appKey=" + appKey + ", appSecretCipher=***]";
        }
    }

    private final CredentialCipher cipher;

    public LingxingCredentialStore(CredentialCipher cipher) { this.cipher = cipher; }

    public Sealed seal(String appKey, String appSecret) {
        return new Sealed(appKey, cipher.encrypt(appSecret));
    }

    public LingxingCredentials open(Sealed sealed) {
        return new LingxingCredentials(sealed.appKey(), cipher.decrypt(sealed.appSecretCipher()));
    }
}
