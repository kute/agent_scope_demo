package org.example.scaffold.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SensitiveTextCipherTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";

    @Test
    void encryptAndDecryptShouldRoundTripWithRandomIv() {
        SensitiveTextCipher cipher = new SensitiveTextCipher(PASSWORD, SALT);

        String first = cipher.encrypt("sk-secret-key-123456");
        String second = cipher.encrypt("sk-secret-key-123456");

        assertTrue(cipher.isConfigured());
        assertThat(first).startsWith(SensitiveTextCipher.CIPHER_TEXT_PREFIX);
        assertThat(second).startsWith(SensitiveTextCipher.CIPHER_TEXT_PREFIX);
        assertNotEquals(first, second, "每次加密应使用随机 IV");
        assertThat(first).doesNotContain("sk-secret-key-123456");
        assertEquals("sk-secret-key-123456", cipher.decrypt(first));
        assertEquals("sk-secret-key-123456", cipher.decrypt(second));
        assertNull(cipher.encrypt(null));
        assertNull(cipher.encrypt("   "));
        assertNull(cipher.decrypt(null));
        assertNull(cipher.decrypt(""));
    }

    @Test
    void wrongKeyOrTamperedCipherTextShouldFailDecrypt() {
        SensitiveTextCipher cipher = new SensitiveTextCipher(PASSWORD, SALT);
        String encrypted = cipher.encrypt("sk-secret-key-123456");

        SensitiveTextCipher otherKey = new SensitiveTextCipher("another-master-password-456", SALT);
        assertThatThrownBy(() -> otherKey.decrypt(encrypted))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("解密敏感文本失败");

        String tampered = encrypted.substring(0, encrypted.length() - 2)
                + (encrypted.endsWith("AA") ? "BB" : "AA");
        assertThatThrownBy(() -> cipher.decrypt(tampered))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("解密敏感文本失败");
    }

    @Test
    void unconfiguredCipherShouldRejectEncryptAndEncryptedDecrypt() {
        SensitiveTextCipher cipher = new SensitiveTextCipher("", "");
        assertThat(cipher.isConfigured()).isFalse();

        assertThatThrownBy(() -> cipher.encrypt("sk-secret"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AGENTSCOPE_MODEL_CRYPTO_PASSWORD");

        String encrypted = new SensitiveTextCipher(PASSWORD, SALT).encrypt("sk-secret");
        assertThatThrownBy(() -> cipher.decrypt(encrypted))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AGENTSCOPE_MODEL_CRYPTO_PASSWORD");
    }

    @Test
    void plaintextStoredValueShouldBeRejectedWithoutLegacyCompatibility() {
        SensitiveTextCipher cipher = new SensitiveTextCipher(PASSWORD, SALT);
        assertThatThrownBy(() -> cipher.decrypt("sk-plaintext"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ENC1:");
    }

    @Test
    void invalidCryptoParametersShouldFailFast() {
        assertThatThrownBy(() -> new SensitiveTextCipher(PASSWORD, ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("必须同时配置");

        assertThatThrownBy(() -> new SensitiveTextCipher("short", SALT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("16");

        assertThatThrownBy(() -> new SensitiveTextCipher(PASSWORD, "abc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("salt");

        assertThatThrownBy(() -> new SensitiveTextCipher(PASSWORD, "1234567890abcdef1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("salt");

        assertThatThrownBy(() -> new SensitiveTextCipher(PASSWORD, "zzzzzzzzzzzzzzzz"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("salt");
    }
}
