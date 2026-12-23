package org.example.scaffold.observability;

import org.example.scaffold.properties.ObservabilityProperties;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OTel 通用配置：仅当 {@code demo.observability.otel.enabled=true} 时注册 SDK 与追踪中间件。
 *
 * <p>默认关闭时不注册任何 Bean，不产生额外运行开销。开启后基于标准 OTLP HTTP endpoint 与
 * headers 初始化 OpenTelemetry SDK，并注册官方追踪中间件适配器。
 */
@Configuration
@EnableConfigurationProperties(ObservabilityProperties.class)
@ConditionalOnProperty(
        prefix = "demo.observability.otel",
        name = "enabled",
        havingValue = "true")
public class OtelConfiguration {

    /**
     * OpenTelemetry SDK 生命周期 Bean：容器关闭时自动 flush 并释放。
     *
     * @param properties 可观测性配置
     * @return OtelSdkLifecycle
     */
    @Bean(destroyMethod = "close")
    public OtelSdkLifecycle otelSdkLifecycle(ObservabilityProperties properties) {
        return new OtelSdkLifecycle(properties);
    }

    /**
     * 注册 OTel 追踪中间件为运行时扩展 Extension。
     *
     * @param lifecycle SDK 生命周期（保证中间件创建前 SDK 已注册）
     * @return MiddlewareExtension
     */
    @Bean
    public MiddlewareExtension otelTracingMiddleware(OtelSdkLifecycle lifecycle) {
        return new OtelTracingMiddleware();
    }
}
