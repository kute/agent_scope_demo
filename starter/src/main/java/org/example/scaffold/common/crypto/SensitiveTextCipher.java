package org.example.scaffold.common.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 通用敏感文本加解密工具：AES-256-GCM，随机 12 字节 IV，128 位认证标签。
 *
 * <p>密钥由主口令（至少 16 字符）与十六进制盐值（至少 16 位偶数长度）经 PBKDF2-HMAC-SHA256
 * 派生；密文格式固定为 {@code ENC1:<Base64(IV || ciphertext || tag)>}，前缀兼作版本标识。
 * 仅接受 {@code ENC1:} 密文，不兼容历史明文；异常信息不包含明文或密文内容。
 */
public class SensitiveTextCipher {

    /** 密文版本前缀。 */
    public static final String CIPHER_TEXT_PREFIX = "ENC1:";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String KEY_ALGORITHM = "AES";
    private static final String KDF_ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int PBKDF2_ITERATIONS = 65_536;
    private static final int KEY_BITS = 256;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int MIN_PASSWORD_LENGTH = 16;
    private static final int MIN_SALT_HEX_LENGTH = 16;
    private static final Pattern HEX_PATTERN = Pattern.compile("^[0-9a-fA-F]+$");

    /** 为空表示未配置加解密能力，仅允许透传场景使用（加密 / 解密密文会报错）。 */
    private final SecretKey secretKey;
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * @param password 主口令，可为空；为空时需同时不传盐值
     * @param salt 十六进制盐值，可为空；与口令必须同时配置或同时为空
     */
    public SensitiveTextCipher(String password, String salt) {
        boolean hasPassword = hasText(password);
        boolean hasSalt = hasText(salt);
        if (hasPassword != hasSalt) {
            throw new IllegalArgumentException("加解密密码 password 与盐值 salt 必须同时配置");
        }
        this.secretKey = hasPassword
                ? deriveKey(validatePassword(password), HexFormat.of().parseHex(validateSalt(salt.trim())))
                : null;
    }

    /** 是否已配置主口令与盐值。 */
    public boolean isConfigured() {
        return secretKey != null;
    }

    /** 加密明文；空白输入返回 {@code null}。 */
    public String encrypt(String plainText) {
        if (!hasText(plainText)) {
            return null;
        }
        if (secretKey == null) {
            throw new IllegalStateException(
                    "未配置加解密密钥，请设置 agentscope.model.crypto.password/salt 或环境变量 AGENTSCOPE_MODEL_CRYPTO_PASSWORD / AGENTSCOPE_MODEL_CRYPTO_SALT");
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[IV_BYTES + encrypted.length];
            System.arraycopy(iv, 0, payload, 0, IV_BYTES);
            System.arraycopy(encrypted, 0, payload, IV_BYTES, encrypted.length);
            return CIPHER_TEXT_PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("加密敏感文本失败", e);
        }
    }

    /** 解密 {@code ENC1:} 密文；空白输入返回 {@code null}。 */
    public String decrypt(String storedText) {
        if (!hasText(storedText)) {
            return null;
        }
        if (!storedText.startsWith(CIPHER_TEXT_PREFIX)) {
            throw new IllegalArgumentException("密文格式不合法：仅支持 ENC1: 前缀的 AES-GCM 密文");
        }
        if (secretKey == null) {
            throw new IllegalStateException(
                    "存在加密数据但未配置加解密密钥，请设置 agentscope.model.crypto.password/salt 或环境变量 AGENTSCOPE_MODEL_CRYPTO_PASSWORD / AGENTSCOPE_MODEL_CRYPTO_SALT");
        }
        try {
            byte[] payload = Base64.getDecoder().decode(storedText.substring(CIPHER_TEXT_PREFIX.length()));
            if (payload.length <= IV_BYTES) {
                throw new IllegalArgumentException("密文长度不合法");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    secretKey,
                    new GCMParameterSpec(TAG_BITS, payload, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(payload, IV_BYTES, payload.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("解密敏感文本失败：密钥不匹配或密文已损坏", e);
        }
    }

    private static SecretKey deriveKey(String password, byte[] salt) {
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(KDF_ALGORITHM);
            KeySpec spec = new PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS);
            return new SecretKeySpec(factory.generateSecret(spec).getEncoded(), KEY_ALGORITHM);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("派生加解密密钥失败", e);
        }
    }

    private static String validatePassword(String password) {
        if (password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("加解密主口令长度不能少于 " + MIN_PASSWORD_LENGTH + " 个字符");
        }
        return password;
    }

    private static String validateSalt(String salt) {
        if (salt.length() < MIN_SALT_HEX_LENGTH
                || salt.length() % 2 != 0
                || !HEX_PATTERN.matcher(salt).matches()) {
            throw new IllegalArgumentException(
                    "agentscope.model.crypto.salt 必须为至少 " + MIN_SALT_HEX_LENGTH + " 位的偶数长度十六进制字符串");
        }
        return salt;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
