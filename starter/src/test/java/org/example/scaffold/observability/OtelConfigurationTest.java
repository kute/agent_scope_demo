package org.example.scaffold.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.example.scaffold.properties.ObservabilityProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * OTel 配置测试：默认关闭不注册 Bean，开启后按标准 OTLP 字段绑定并注册中间件。
 */
class OtelConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ObservabilityConfiguration.class, OtelConfiguration.class);

    @Test
    void shouldBeNoopByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(OtelTracingMiddleware.class);
            assertThat(context).hasSingleBean(AgentMetrics.class);
            ObservabilityProperties properties = context.getBean(ObservabilityProperties.class);
            assertThat(properties.getOtel().isEnabled()).isFalse();
            assertThat(properties.getOtel().getEndpoint()).isEmpty();
            assertThat(properties.getOtel().getHeaders()).isEmpty();
            assertThat(properties.getOtel().getHeaders()).doesNotContainKey("Authorization");
        });
    }

    @Test
    void shouldRegisterMiddlewareWhenEnabledAndBindStandardOtlpFields() {
        contextRunner
                .withPropertyValues(
                        "demo.observability.otel.enabled=true",
                        "demo.observability.otel.endpoint=http://collector.example:4318/v1/traces",
                        "demo.observability.otel.headers.Authorization=Bearer test-token")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(OtelTracingMiddleware.class);
                    ObservabilityProperties properties = context.getBean(ObservabilityProperties.class);
                    assertThat(properties.getOtel().isEnabled()).isTrue();
                    assertThat(properties.getOtel().getEndpoint())
                            .isEqualTo("http://collector.example:4318/v1/traces");
                    assertThat(properties.getOtel().getHeaders())
                            .containsEntry("Authorization", "Bearer test-token");

                    OtelTracingMiddleware middleware = context.getBean(OtelTracingMiddleware.class);
                    assertThat(middleware.middleware()).isSameAs(middleware);
                    assertThat(middleware.getOrder()).isEqualTo(800);
                });
    }

    @Test
    void shouldNormalizeOtlpEndpoint() {
        assertThat(OtelSdkLifecycle.normalizeEndpoint(null))
                .isEqualTo("http://localhost:4318/v1/traces");
        assertThat(OtelSdkLifecycle.normalizeEndpoint("http://collector:4318"))
                .isEqualTo("http://collector:4318/v1/traces");
        assertThat(OtelSdkLifecycle.normalizeEndpoint("http://collector:4318/"))
                .isEqualTo("http://collector:4318/v1/traces");
        assertThat(OtelSdkLifecycle.normalizeEndpoint("http://collector:4318/v1/traces"))
                .isEqualTo("http://collector:4318/v1/traces");
        assertThat(OtelSdkLifecycle.normalizeEndpoint("http://collector:4318/custom/path"))
                .isEqualTo("http://collector:4318/custom/path");
    }

    @Test
    void shouldKeepOtelDisabledWhenExplicitFalse() {
        contextRunner
                .withPropertyValues("demo.observability.otel.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(OtelTracingMiddleware.class);
                });
    }
}
