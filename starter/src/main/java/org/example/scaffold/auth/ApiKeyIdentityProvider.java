package org.example.scaffold.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.example.scaffold.properties.AuthProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 基于共享 API Key 的最小身份认证实现。
 *
 * <p>凭据来源（二选一）：
 * <ul>
 *   <li>{@code Authorization: Bearer <api-key>}</li>
 *   <li>{@code X-API-Key: <api-key>}</li>
 * </ul>
 *
 * <p>安全约定：
 * <ul>
 *   <li>未配置 {@code demo.auth.api-key} 时一律认证失败，不放行任何请求；</li>
 *   <li>使用 SHA-256 摘要 + {@link MessageDigest#isEqual} 做常量时间比较，避免按字节提前返回；</li>
 *   <li>日志与异常信息不输出凭据值。</li>
 * </ul>
 */
public class ApiKeyIdentityProvider implements IdentityProvider {

    /** API Key 请求头名称。 */
    public static final String API_KEY_HEADER = "X-API-Key";

    private final AuthProperties properties;

    /**
     * 创建 API Key 认证器。
     *
     * @param properties 鉴权配置
     */
    public ApiKeyIdentityProvider(AuthProperties properties) {
        this.properties = properties;
    }

    @Override
    public Mono<RequestIdentity> authenticate(ServerWebExchange exchange) {
        if (!properties.hasApiKey()) {
            return Mono.empty();
        }
        String candidate = extractApiKey(exchange);
        if (candidate == null || candidate.isBlank()) {
            return Mono.empty();
        }
        if (!constantTimeEquals(candidate.trim(), properties.getApiKey().trim())) {
            return Mono.empty();
        }
        return Mono.just(new RequestIdentity(
                properties.getApiKeyUserId(), normalizeRoles(properties.getApiKeyRoles())));
    }

    /** 从 Authorization: Bearer 或 X-API-Key 提取候选密钥，均缺失时返回 null。 */
    private static String extractApiKey(ServerWebExchange exchange) {
        HttpHeaders headers = exchange.getRequest().getHeaders();
        String authorization = headers.getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return authorization.substring(7);
        }
        return headers.getFirst(API_KEY_HEADER);
    }

    /**
     * 常量时间字符串比较：先分别计算 SHA-256 摘要，再对定长摘要做 {@link MessageDigest#isEqual}。
     * 摘要可掩盖输入长度差异，避免按长度或前缀 timing 泄露信息。
     */
    private static boolean constantTimeEquals(String provided, String expected) {
        return MessageDigest.isEqual(sha256(provided), sha256(expected));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", e);
        }
    }

    private static Set<String> normalizeRoles(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        List<String> copy = new ArrayList<>(roles);
        for (String role : copy) {
            if (role != null && !role.isBlank()) {
                normalized.add(role.trim());
            }
        }
        return normalized;
    }
}
