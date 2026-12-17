package org.example.component;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.middleware.ReasoningInput;
import java.util.function.Function;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 自定义中间件：对 Agent 全生命周期做结构化审计日志与耗时统计。
 *
 * <p>Middleware 是“洋葱模型”：每个钩子都拿到一个 {@code next} 函数。
 * 你可以在 {@code next.apply(input)} 之前做前置处理、用 Reactor 操作符观察/改写事件流、
 * 在流结束后做后置处理。
 *
 * <p>AgentScope 2.0.5 提供五个可覆写的钩子（本类全部实现）：
 * <ol>
 *   <li>{@link #onAgent}：包裹一整轮回复（一次 call）；</li>
 *   <li>{@link #onReasoning}：包裹每轮 ReAct 循环中的“推理”阶段；</li>
 *   <li>{@link #onActing}：包裹每个工具调用（行动）阶段；</li>
 *   <li>{@link #onModelCall}：包裹一次底层模型 API 调用；</li>
 *   <li>{@link #onSystemPrompt}：对最终系统提示词做管道式改写（左到右顺序执行）。</li>
 * </ol>
 *
 * <p>注意：中间件实例会被复用，不要在实例字段里保存“单次请求”的状态；
 * 单次请求的上下文应放在 {@link RuntimeContext} 中（其 Map 是线程安全的）。
 */
public class AuditLogMiddleware implements MiddlewareBase {

    /** RuntimeContext 中保存“本轮请求 ID”的 key，由 onAgent 写入，后续钩子读取。 */
    public static final String CTX_REQUEST_ID = "demo.requestId";
    /** RuntimeContext 中保存“本轮开始时间戳”的 key。 */
    public static final String CTX_START_NANOS = "demo.startNanos";

    /**
     * 优先级：数值越大越靠外层（越早看到事件、越晚做后置处理）。
     * 默认值是 1；这里显式设为 100，确保审计中间件处于较外层。
     */
    @Override
    public int order() {
        return 100;
    }

    /** 钩子 1：包裹整轮 Agent 调用。 */
    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent,
            RuntimeContext ctx,
            AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        long start = System.nanoTime();
        // 将请求级信息写入 RuntimeContext，后续钩子与工具都可以读取。
        ctx.put(CTX_START_NANOS, start);
        ctx.put(CTX_REQUEST_ID, java.util.UUID.randomUUID().toString().substring(0, 8));

        System.out.printf(
                "[audit][agent] 开始 name=%s user=%s session=%s reqId=%s%n",
                agent.getName(),
                ctx.getUserId() == null ? "-" : ctx.getUserId(),
                ctx.getSessionId() == null ? "-" : ctx.getSessionId(),
                ctx.get(CTX_REQUEST_ID));

        return next.apply(input)
                .doOnComplete(() -> System.out.printf(
                        "[audit][agent] 完成 name=%s 耗时=%dms%n",
                        agent.getName(), elapsedMs(start)))
                .doOnError(err -> System.out.printf(
                        "[audit][agent] 异常 name=%s 耗时=%dms error=%s%n",
                        agent.getName(), elapsedMs(start), err.getMessage()));
    }

    /** 钩子 2：包裹每轮 ReAct 的推理阶段。 */
    @Override
    public Flux<AgentEvent> onReasoning(
            Agent agent,
            RuntimeContext ctx,
            ReasoningInput input,
            Function<ReasoningInput, Flux<AgentEvent>> next) {
        long start = System.nanoTime();
        return next.apply(input)
                .doOnComplete(() -> System.out.printf(
                        "[audit][reasoning] 推理结束 reqId=%s 耗时=%dms%n",
                        ctx.get(CTX_REQUEST_ID), elapsedMs(start)));
    }

    /** 钩子 3：包裹每次工具执行（行动阶段）。 */
    @Override
    public Flux<AgentEvent> onActing(
            Agent agent,
            RuntimeContext ctx,
            ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {
        long start = System.nanoTime();
        return next.apply(input)
                .doOnComplete(() -> System.out.printf(
                        "[audit][acting] 工具阶段结束 reqId=%s 耗时=%dms%n",
                        ctx.get(CTX_REQUEST_ID), elapsedMs(start)));
    }

    /** 钩子 4：包裹每一次底层模型调用，可用于统计耗时 / 限流 / 重试。 */
    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext ctx,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        long start = System.nanoTime();
        return next.apply(input)
                .doFinally(signal -> System.out.printf(
                        "[audit][model] 模型调用结束 reqId=%s 耗时=%dms signal=%s%n",
                        ctx.get(CTX_REQUEST_ID), elapsedMs(start), signal));
    }

    /**
     * 钩子 5：系统提示词的管道式改写。
     *
     * <p>这里只追加一小段全局约束作为演示；如不需要改写，直接返回
     * {@code Mono.just(currentPrompt)} 即可。Harness 的工作区上下文
     * （AGENTS.md / MEMORY.md / knowledge 等）由内置中间件负责组装。
     */
    @Override
    public Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String currentPrompt) {
        String suffix = "\n\n## 审计中间件附加约束\n- 始终使用清晰、可验证的表述，不确定时明确说明。\n";
        return Mono.just(currentPrompt + suffix);
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
