package org.example.scaffold.admin;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.AdminProperties;

/**
 * 管理后台登录令牌服务：内存态令牌，进程重启后失效。
 *
 * <p>设计取舍：管理后台是脚手架自带的运维入口，不引入 Spring Security；
 * 密码校验用常量时间比较，令牌为 256 位随机数，登录失败不区分「密码错误」与「未配置」。
 *
 * <p>多实例部署时应替换为共享会话存储（如 Redis）或接入统一认证，本类是可替换的默认实现。
 */
@Slf4j
public class AdminTokenService {

    private final AdminProperties properties;
    private final SecureRandom secureRandom = new SecureRandom();
    private final ConcurrentMap<String, Long> tokens = new ConcurrentHashMap<>();

    /**
     * 创建令牌服务。
     *
     * @param properties 管理后台配置
     */
    public AdminTokenService(AdminProperties properties) {
        this.properties = properties;
    }

    /** 是否已配置管理后台密码；未配置时后台整体不可用。 */
    public boolean isConfigured() {
        return properties.hasPassword();
    }

    /**
     * 校验登录密码（常量时间比较，避免时序侧信道）。
     *
     * @param candidate 用户输入的密码
     * @return 密码是否正确
     */
    public boolean matchesPassword(String candidate) {
        if (!isConfigured() || candidate == null) {
            return false;
        }
        byte[] expected = properties.getPassword().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] actual = candidate.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return java.security.MessageDigest.isEqual(expected, actual);
    }

    /**
     * 签发登录令牌。
     *
     * @return 令牌字符串
     */
    public String issue() {
        purgeExpired();
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expiresAt = System.currentTimeMillis() + ttlMillis();
        tokens.put(token, expiresAt);
        return token;
    }

    /**
     * 校验令牌是否有效（存在且未过期）。
     *
     * @param token 令牌
     * @return 是否有效
     */
    public boolean validate(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        Long expiresAt = tokens.get(token);
        if (expiresAt == null) {
            return false;
        }
        if (expiresAt <= System.currentTimeMillis()) {
            tokens.remove(token);
            return false;
        }
        return true;
    }

    /**
     * 主动注销令牌。
     *
     * @param token 令牌
     */
    public void revoke(String token) {
        if (token != null) {
            tokens.remove(token);
        }
    }

    private long ttlMillis() {
        Duration ttl = properties.getTokenTtl();
        return ttl == null || ttl.isZero() || ttl.isNegative() ? Duration.ofHours(8).toMillis() : ttl.toMillis();
    }

    /** 清理过期令牌，避免内存无限增长。 */
    private void purgeExpired() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Long>> iterator = tokens.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue() <= now) {
                iterator.remove();
            }
        }
    }
}
