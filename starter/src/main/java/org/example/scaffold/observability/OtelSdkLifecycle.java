package org.example.scaffold.observability;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import java.net.URI;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.ObservabilityProperties;

/**
 * OpenTelemetry SDK 生命周期管理：按标准 OTLP HTTP 配置注册全局 SDK，容器关闭时刷新并释放。
 *
 * <p>只在 {@code demo.observability.otel.enabled=true} 时创建；headers 等敏感配置只来自环境变量
 * 或本地忽略文件，日志不输出 headers 内容。
 */
@Slf4j
public class OtelSdkLifecycle implements AutoCloseable {

    private final SdkTracerProvider tracerProvider;

    /**
     * 创建并注册全局 OpenTelemetry SDK。
     *
     * @param properties 可观测性配置
     */
    public OtelSdkLifecycle(ObservabilityProperties properties) {
        ObservabilityProperties.Otel otel = properties.getOtel();
        String endpoint = normalizeEndpoint(otel.getEndpoint());
        var exporterBuilder = OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint)
                .setTimeout(otel.getTimeout());
        if (otel.getHeaders() != null) {
            otel.getHeaders().forEach(exporterBuilder::addHeader);
        }
        Resource resource = Resource.getDefault().merge(Resource.create(
                Attributes.of(AttributeKey.stringKey("service.name"),
                        otel.getServiceName() == null ? "agentscope-scaffold" : otel.getServiceName())));
        this.tracerProvider = SdkTracerProvider.builder()
                .setResource(resource)
                .addSpanProcessor(BatchSpanProcessor.builder(exporterBuilder.build()).build())
                .build();
        OpenTelemetrySdk.builder()
                .setTracerProvider(tracerProvider)
                .buildAndRegisterGlobal();
        log.info("[observability][otel] OpenTelemetry SDK 已注册：endpoint={}，serviceName={}，headersCount={}",
                endpoint,
                otel.getServiceName(),
                otel.getHeaders() == null ? 0 : otel.getHeaders().size());
    }

    /**
     * 归一化 OTLP HTTP endpoint：标准环境变量 {@code OTEL_EXPORTER_OTLP_ENDPOINT} 通常只给基础地址，
     * 这里在路径为空时补齐 {@code /v1/traces}；已显式指定完整路径时保持原样。
     */
    static String normalizeEndpoint(String raw) {
        String endpoint = raw == null || raw.isBlank()
                ? "http://localhost:4318/v1/traces"
                : raw.trim();
        String trimmed = endpoint.replaceAll("/+$", "");
        if (trimmed.endsWith("/v1/traces")) {
            return trimmed;
        }
        try {
            URI uri = URI.create(trimmed);
            String path = uri.getPath();
            if (path == null || path.isBlank() || "/".equals(path)) {
                return trimmed + "/v1/traces";
            }
        } catch (IllegalArgumentException ignored) {
            // 非法 URL 保留原值，由 exporter 构建阶段抛出明确错误
        }
        return trimmed;
    }

    @Override
    public void close() {
        try {
            tracerProvider.close();
        } catch (Exception e) {
            log.warn("[observability][otel] 关闭 OpenTelemetry SDK 异常：error={}",
                    e.getClass().getSimpleName());
        }
    }
}
