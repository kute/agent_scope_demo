package org.example.scaffold.observability;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import java.util.function.Function;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

/**
 * OTel 追踪中间件适配器：把 AgentScope 官方 {@link io.agentscope.core.tracing.OtelTracingMiddleware}
 * 接入脚手架的 {@link MiddlewareExtension} 体系。
 *
 * <p>官方中间件基于全局 {@code OpenTelemetry} 实例记录 {@code invoke_agent} / {@code chat} /
 * {@code execute_tool} 嵌套 span；未注册 SDK 时所有钩子直接透传，几乎无额外开销。
 * 本类只负责适配扩展接口与排序，不重复实现追踪逻辑。
 */
public class OtelTracingMiddleware
        implements MiddlewareBase, MiddlewareExtension, Ordered {

    private final io.agentscope.core.tracing.OtelTracingMiddleware delegate =
            new io.agentscope.core.tracing.OtelTracingMiddleware();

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
        return delegate.onAgent(agent, ctx, input, next);
    }

    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext ctx,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        return delegate.onModelCall(agent, ctx, input, next);
    }

    @Override
    public Flux<AgentEvent> onActing(
            Agent agent,
            RuntimeContext ctx,
            ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {
        return delegate.onActing(agent, ctx, input, next);
    }
}
