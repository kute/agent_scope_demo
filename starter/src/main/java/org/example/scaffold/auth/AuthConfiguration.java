package org.example.scaffold.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Locale;
import org.example.scaffold.properties.AuthProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 最小鉴权装配：按配置注册 {@link IdentityProvider} 与 {@link AuthWebFilter}。
 *
 * <p>自定义 {@link IdentityProvider} Bean（例如后续 JWT/OAuth2 Resource Server 实现）存在时，
 * 默认 API Key 实现自动退让；启用鉴权但缺少密钥或模式不支持时在启动阶段快速失败。
 */
@Configuration
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfiguration {

    /**
     * 默认 API Key 身份认证器；仅当业务未提供自定义 {@link IdentityProvider} 时生效。
     *
     * @param properties 鉴权配置
     * @return IdentityProvider
     */
    @Bean
    @ConditionalOnMissingBean(IdentityProvider.class)
    public IdentityProvider apiKeyIdentityProvider(AuthProperties properties) {
        return new ApiKeyIdentityProvider(properties);
    }

    /**
     * 仅在 {@code demo.auth.enabled=true} 时注册鉴权过滤器。
     *
     * @param identityProvider 身份认证 SPI
     * @param objectMapper     JSON 序列化器
     * @param properties       鉴权配置
     * @return AuthWebFilter
     */
    @Bean
    @ConditionalOnProperty(prefix = "demo.auth", name = "enabled", havingValue = "true")
    public AuthWebFilter authWebFilter(
            IdentityProvider identityProvider,
            ObjectMapper objectMapper,
            AuthProperties properties) {
        String mode = properties.getMode() == null
                ? ""
                : properties.getMode().trim().toLowerCase(Locale.ROOT);
        if (!"apikey".equals(mode)) {
            throw new IllegalStateException(
                    "不支持的鉴权模式 demo.auth.mode=" + mode + "，当前仅支持 apikey");
        }
        if (!properties.hasApiKey()) {
            throw new IllegalStateException(
                    "已启用鉴权但未配置 demo.auth.api-key，请通过环境变量 DEMO_AUTH_API_KEY 或本地忽略配置注入");
        }
        return new AuthWebFilter(identityProvider, objectMapper, properties);
    }
}
