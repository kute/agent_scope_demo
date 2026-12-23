package org.example.scaffold.properties;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 可观测性配置，绑定 {@code demo.observability.*}。
 *
 * <p>OTel 相关配置统一使用标准 OTLP 字段；敏感 headers 只能通过环境变量或本地忽略配置注入，
 * 不在仓库中写死任何厂商地址与密钥。
 */
@Data
@ConfigurationProperties(prefix = "demo.observability")
public class ObservabilityProperties {

    /** TraceId 相关配置。 */
    private Trace trace = new Trace();

    /** OTel 相关配置，默认关闭。 */
    private Otel otel = new Otel();

    /** 指标导出配置。 */
    private Metrics metrics = new Metrics();

    /** Trace 配置。 */
    @Data
    public static class Trace {

        /** 是否启用 TraceId 过滤与响应头透传。 */
        private boolean enabled = true;
    }

    /** OTel 配置。 */
    @Data
    public static class Otel {

        /** 是否启用 OTel 追踪中间件（默认关闭）。 */
        private boolean enabled = false;

        /** OTLP HTTP endpoint，由部署环境注入。 */
        private String endpoint = "";

        /** OTLP 请求头，敏感，仅从环境变量或本地忽略文件注入。 */
        private Map<String, String> headers = new HashMap<>();

        /** OTEL 服务名，写入 span 的 service.name 资源属性。 */
        private String serviceName = "agentscope-scaffold";

        /** 导出超时。 */
        private Duration timeout = Duration.ofSeconds(10);
    }

    /** 指标配置。 */
    @Data
    public static class Metrics {

        /** 是否注册 Prometheus MeterRegistry 并暴露 /actuator/prometheus（默认关闭）。 */
        private boolean prometheusEnabled = false;
    }
}
