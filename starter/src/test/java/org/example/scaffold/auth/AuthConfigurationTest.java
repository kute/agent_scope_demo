package org.example.scaffold.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.scaffold.properties.AuthProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 鉴权装配测试：默认关闭不注册过滤器、启用后校验密钥与模式、自定义 IdentityProvider 优先。
 */
class AuthConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
            .withUserConfiguration(AuthConfiguration.class);

    @Test
    void disabledByDefaultShouldNotRegisterFilter() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(AuthWebFilter.class);
            assertThat(context).hasSingleBean(IdentityProvider.class);
            AuthProperties properties = context.getBean(AuthProperties.class);
            assertThat(properties.isEnabled()).isFalse();
            assertThat(properties.getMode()).isEqualTo("apikey");
        });
    }

    @Test
    void enabledWithKeyShouldRegisterFilterAndBindProperties() {
        contextRunner
                .withPropertyValues(
                        "demo.auth.enabled=true",
                        "demo.auth.api-key=secret-key-123",
                        "demo.auth.api-key-user-id=u-1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(AuthWebFilter.class);
                    AuthProperties properties = context.getBean(AuthProperties.class);
                    assertThat(properties.hasApiKey()).isTrue();
                    assertThat(properties.getApiKeyUserId()).isEqualTo("u-1");
                    assertThat(properties.toString()).doesNotContain("secret-key-123");
                });
    }

    @Test
    void enabledWithoutKeyShouldFailFast() {
        contextRunner
                .withPropertyValues("demo.auth.enabled=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("demo.auth.api-key");
                });
    }

    @Test
    void unsupportedModeShouldFailFast() {
        contextRunner
                .withPropertyValues(
                        "demo.auth.enabled=true",
                        "demo.auth.api-key=secret-key-123",
                        "demo.auth.mode=jwt")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("demo.auth.mode");
                });
    }

    @Test
    void customIdentityProviderShouldTakePrecedence() {
        contextRunner
                .withBean(IdentityProvider.class, () -> exchange -> reactor.core.publisher.Mono.empty())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(IdentityProvider.class);
                    assertThat(context.getBean(IdentityProvider.class))
                            .isNotInstanceOf(ApiKeyIdentityProvider.class);
                });
    }

    @Test
    void apiKeyProviderShouldNotRequireObjectMapper() {
        new ApplicationContextRunner()
                .withUserConfiguration(AuthConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(IdentityProvider.class);
                });
    }
}
