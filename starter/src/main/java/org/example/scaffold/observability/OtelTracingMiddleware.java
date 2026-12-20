package org.example.scaffold.observability;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.ObservabilityProperties;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

/**
 * OTel 追踪接入点中间件：仅在 {@code demo.observability.otel.enabled=true} 时装配。
 *
 * <p>当前版本只记录低敏的 trace/run 标识与耗时，不记录 Prompt/正文/密钥，也不绑定任何厂商字段。
 * 生产需要真正导出 OTLP 时，可在此中间件中基于标准 OTLP endpoint/headers 注入 OpenTelemetry SDK 实现，
 * 配置值仅从环境变量或本地忽略文件读取。
 */
@Slf4j
public class OtelTracingMiddleware
        implements MiddlewareBase, MiddlewareExtension, Ordered {

    private final ObservabilityProperties properties;

    public OtelTracingMiddleware(ObservabilityProperties properties) {
        this.properties = properties;
    }

    @Override
    public int getOrder() {
        return 800;
    }

    @Override
    public int order() {
        return getOrder();
    }

    @Override
    public MiddlewareBase middleware() {
        return this;
    }

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent,
            RuntimeContext ctx,
            AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        long start = System.nanoTime();
        String traceId = String.valueOf(ctx.get(RuntimeContextKeys.TRACE_ID));
        String runId = String.valueOf(ctx.get(RuntimeContextKeys.RUN_ID));
        boolean endpointConfigured = properties.getOtel().getEndpoint() != null
                && !properties.getOtel().getEndpoint().isBlank();
        log.debug("[observability][otel] 开始 traceId={} runId={} endpointConfigured={}",
                traceId, runId, endpointConfigured);
        return next.apply(input)
                .doFinally(signal -> log.debug(
                        "[observability][otel] 结束 traceId={} runId={} signal={} durationMs={}",
                        traceId, runId, signal, (System.nanoTime() - start) / 1_000_000L));
    }
}
