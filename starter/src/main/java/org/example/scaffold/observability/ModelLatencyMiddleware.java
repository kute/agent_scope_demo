package org.example.scaffold.observability;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

/**
 * 模型调用耗时中间件：在 {@link #onModelCall} 包装一次模型调用，记录 TTFT、总耗时与 token 用量。
 *
 * <p>日志只包含 traceId/runId/sessionId/model/耗时/token 等低敏信息，不输出 Prompt、消息正文或密钥。
 * 该中间件优先级较高（order=900），靠近模型调用最外层以覆盖重试与完整耗时。
 */
@Slf4j
@Component
public class ModelLatencyMiddleware
        implements MiddlewareBase, MiddlewareExtension, Ordered {

    private final AgentMetrics metrics;

    public ModelLatencyMiddleware(AgentMetrics metrics) {
        this.metrics = metrics;
    }

    @Override
    public int getOrder() {
        return 900;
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
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext ctx,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        long startNanos = System.nanoTime();
        AtomicLong firstTokenNanos = new AtomicLong(-1L);
        AtomicBoolean firstSeen = new AtomicBoolean(false);
        AtomicInteger inputTokens = new AtomicInteger(0);
        AtomicInteger outputTokens = new AtomicInteger(0);
        AtomicInteger totalTokens = new AtomicInteger(0);
        AtomicReference<String> modelName = new AtomicReference<>(resolveModelName(input));
        String traceId = resolveTraceId(ctx);
        String runId = stringValue(ctx.get(RuntimeContextKeys.RUN_ID));
        String sessionId = stringValue(ctx.get(RuntimeContextKeys.SESSION_ID));

        return next.apply(input)
                .doOnNext(event -> {
                    if (firstSeen.compareAndSet(false, true)) {
                        firstTokenNanos.set(System.nanoTime() - startNanos);
                    }
                    if (event instanceof ModelCallEndEvent end && end.getUsage() != null) {
                        inputTokens.set(end.getUsage().getInputTokens());
                        outputTokens.set(end.getUsage().getOutputTokens());
                        totalTokens.set(end.getUsage().getTotalTokens());
                    }
                })
                .doFinally(signal -> finishModelCall(
                        traceId, runId, sessionId, modelName.get(),
                        startNanos, firstTokenNanos.get(), signal,
                        inputTokens.get(), outputTokens.get(), totalTokens.get()));
    }

    private void finishModelCall(
            String traceId,
            String runId,
            String sessionId,
            String model,
            long startNanos,
            long firstTokenNanos,
            SignalType signal,
            int inputTokens,
            int outputTokens,
            int totalTokens) {
        long durationNanos = Math.max(0L, System.nanoTime() - startNanos);
        String status = mapStatus(signal);
        long ttftMs = firstTokenNanos >= 0 ? firstTokenNanos / 1_000_000L : -1L;
        long durationMs = durationNanos / 1_000_000L;
        log.info("[observability][model] traceId={} runId={} sessionId={} model={} status={} "
                        + "ttftMs={} durationMs={} inputTokens={} outputTokens={} totalTokens={}",
                traceId, runId, sessionId, model, status, ttftMs, durationMs,
                inputTokens, outputTokens, totalTokens);
        metrics.recordModelCall(model, status, durationNanos, firstTokenNanos);
    }

    private static String mapStatus(SignalType signal) {
        if (signal == SignalType.ON_ERROR) {
            return "ERROR";
        }
        if (signal == SignalType.CANCEL) {
            return "CANCELLED";
        }
        return "SUCCESS";
    }

    private static String resolveModelName(ModelCallInput input) {
        try {
            if (input != null && input.model() != null && input.model().getModelName() != null) {
                return input.model().getModelName();
            }
        } catch (Exception ignored) {
            // 模型名读取失败不影响主流程。
        }
        return "unknown";
    }

    private static String resolveTraceId(RuntimeContext ctx) {
        String traceId = stringValue(ctx.get(RuntimeContextKeys.TRACE_ID));
        return traceId.isBlank() ? "unknown" : traceId;
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
