package org.example.scaffold.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheus.PrometheusConfig;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import jakarta.annotation.PostConstruct;
import org.example.scaffold.common.logging.ReactorLogContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.example.scaffold.properties.ObservabilityProperties;

/**
 * 可观测性基础装配：注册指标门面。
 *
 * <p>OTel 追踪为可选能力，独立放在 {@link OtelConfiguration} 中，默认关闭、不影响主链路。
 * TraceId 过滤器由 {@link TraceFilter} 按 {@code demo.observability.trace.enabled} 条件装配。
 */
@Configuration
@EnableConfigurationProperties(ObservabilityProperties.class)
public class ObservabilityConfiguration {

    /** 安装 Reactor Context → MDC 传播钩子，保证异步线程日志同样携带 traceId 等链路字段。 */
    @PostConstruct
    void installLogContextPropagation() {
        ReactorLogContext.install();
    }

    /**
     * Prometheus 指标注册表：仅在 {@code demo.observability.metrics.prometheus-enabled=true} 时注册，
     * 配合 Actuator 暴露 {@code /actuator/prometheus}。
     *
     * @return PrometheusMeterRegistry
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "demo.observability.metrics",
            name = "prometheus-enabled",
            havingValue = "true")
    public PrometheusMeterRegistry prometheusMeterRegistry() {
        return new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    }

    /**
     * 兜底指标注册表：容器中没有 {@link MeterRegistry} 时注册一个内存实现，
     * 保证 {@code RunMetrics} / {@code AgentMetrics} 真正记录指标，并让管理后台「指标监控」有数据可看。
     *
     * @return MeterRegistry
     */
    @Bean
    @ConditionalOnMissingBean(MeterRegistry.class)
    public MeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    /**
     * 指标门面：存在 {@link MeterRegistry} 时写入指标，否则安全降级为空操作。
     *
     * @param registryProvider Spring 容器中的 MeterRegistry（可选）
     * @return AgentMetrics
     */
    @Bean
    public AgentMetrics agentMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        return new AgentMetrics(registryProvider.getIfAvailable());
    }

    /**
     * run 执行链路指标门面：存在 {@link MeterRegistry} 时写入指标，否则安全降级为空操作。
     *
     * @param registryProvider Spring 容器中的 MeterRegistry（可选）
     * @return RunMetrics
     */
    @Bean
    public RunMetrics runMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        return new RunMetrics(registryProvider.getIfAvailable());
    }
}
