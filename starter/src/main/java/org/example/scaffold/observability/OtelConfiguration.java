package org.example.scaffold.observability;

import org.example.scaffold.properties.ObservabilityProperties;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OTel 通用配置：仅当 {@code demo.observability.otel.enabled=true} 时注册追踪中间件。
 *
 * <p>默认关闭时不注册任何 Bean，不产生额外运行开销。开启后只读取标准 OTLP HTTP endpoint
 * 与 headers 配置；敏感 headers 只能通过环境变量或本地忽略配置注入，仓库不写死任何厂商地址或密钥。
 * 后续接入 OpenTelemetry SDK 时，在此配置中基于上述标准字段导出，不绑定 Langfuse 等专用字段。
 */
@Configuration
@EnableConfigurationProperties(ObservabilityProperties.class)
@ConditionalOnProperty(
        prefix = "demo.observability.otel",
        name = "enabled",
        havingValue = "true")
public class OtelConfiguration {

    /**
     * 注册 OTel 追踪中间件为运行时扩展 Extension。
     *
     * @param properties 可观测性配置
     * @return MiddlewareExtension
     */
    @Bean
    public MiddlewareExtension otelTracingMiddleware(ObservabilityProperties properties) {
        return new OtelTracingMiddleware(properties);
    }
}
