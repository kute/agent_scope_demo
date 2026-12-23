package org.example.scaffold.observability;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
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
        String endpoint = otel.getEndpoint() == null || otel.getEndpoint().isBlank()
                ? "http://localhost:4318/v1/traces"
                : otel.getEndpoint().trim();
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
