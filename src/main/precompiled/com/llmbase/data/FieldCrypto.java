package com.llmbase.data;

import org.kissweb.Crypto;

import com.llmbase.Config;

/**
 * Encryption for dynamic fields flagged <code>encrypted</code> (LLMBase-Spec.md
 * D-M5): ONE installation-wide key in <code>application.ini</code>
 * (<code>LlmBaseEncryptionKey</code>), used only here.  A Base64-encoded 256-bit
 * key (from <code>Crypto.generateKeyBase64()</code>) is used directly; any
 * other non-empty string is treated as a passphrase (PBKDF2-derived).  Values
 * are stored as Base64 ciphertext text.  A missing key is a LOUD failure —
 * never silent plaintext.
 */
public final class FieldCrypto {

    private static Crypto crypto;
    private static String cryptoKey;   // the key string the cached instance was built from

    private FieldCrypto() {}

    public static String encrypt(String plaintext) throws Exception {
        return instance().encrypt(plaintext);
    }

    public static String decrypt(String ciphertext) throws Exception {
        return instance().decrypt(ciphertext);
    }

    /** Whether the installation key is configured. */
    public static boolean keyConfigured() {
        return !Config.get().getEncryptionKey().isEmpty();
    }

    private static synchronized Crypto instance() throws Exception {
        String key = Config.get().getEncryptionKey();
        if (key.isEmpty())
            throw new Exception("This field is encrypted but LlmBaseEncryptionKey is not configured "
                    + "in application.ini");
        if (crypto != null  &&  key.equals(cryptoKey))
            return crypto;
        Crypto built;
        try {
            built = Crypto.fromKeyBase64(key);          // a generated 256-bit key
        } catch (IllegalArgumentException e) {
            built = Crypto.deriveOnce(key, null);       // any other string: a passphrase
        }
        crypto = built;
        cryptoKey = key;
        return built;
    }
}
