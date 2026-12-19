package org.example.scaffold.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 模型 API Key 加密配置，绑定 {@code agentscope.model.crypto.*}。
 *
 * <p>推荐通过环境变量注入，避免明文密钥进入代码仓库或配置文件：
 * <ul>
 *   <li>{@code AGENTSCOPE_MODEL_CRYPTO_PASSWORD}：主口令，至少 16 个字符；</li>
 *   <li>{@code AGENTSCOPE_MODEL_CRYPTO_SALT}：PBKDF2 盐值，偶数长度十六进制字符串（至少 16 位）。</li>
 * </ul>
 *
 * <p>两项都不配置时表示未启用加解密：此时仍可使用 {@code demo.model.*} 兜底配置启动，
 * 但无法写入或读取数据库中的 {@code ENC1:} 密文。
 */
@Data
@ConfigurationProperties(prefix = "agentscope.model.crypto")
public class ModelCryptoProperties {

    /** 主口令（至少 16 个字符），不要提交到仓库。 */
    private String password = "";

    /** PBKDF2 盐值，偶数长度十六进制字符串（至少 16 位）。 */
    private String salt = "";

    /** 是否已提供主口令。 */
    public boolean hasPassword() {
        return password != null && !password.isBlank();
    }

    /** 是否已提供盐值。 */
    public boolean hasSalt() {
        return salt != null && !salt.isBlank();
    }
}
