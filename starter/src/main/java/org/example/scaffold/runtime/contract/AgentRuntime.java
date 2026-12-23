package org.example.scaffold.runtime.contract;

import com.fasterxml.jackson.databind.JsonNode;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Agent 运行时门面：上层（Worker、HTTP、演示）只依赖该接口，不直接依赖 {@code HarnessAgent}。
 *
 * <p>实现约定：
 * <ul>
 *   <li>{@link #stream(AgentCommand)} 返回冷流，每次订阅代表一次独立执行；</li>
 *   <li>同一 {@code runId} 不允许并发执行；同一会话默认也不允许并发执行；</li>
 *   <li>订阅取消只停止事件消费，真正停止执行必须调用 {@link #cancel(String)}；</li>
 *   <li>实现负责释放本次执行创建的 Agent 资源。</li>
 * </ul>
 */
public interface AgentRuntime {

    /**
     * 执行一次 Agent 命令并流式返回稳定事件。
     *
     * @param command 执行命令
     * @return 事件流；执行失败时以 {@link AgentRuntimeEvent.Error} 结束，不向调用方抛出底层异常
     */
    Flux<AgentRuntimeEvent> stream(AgentCommand command);

    /**
     * 取消指定 run 的本地执行。
     *
     * <p>幂等：run 不存在或已结束时返回 {@code false}。
     *
     * @param runId 运行标识
     * @return 是否成功发出取消信号
     */
    boolean cancel(String runId);

    /**
     * 判断指定 run 是否仍在本地执行。
     *
     * @param runId 运行标识
     * @return 正在执行返回 {@code true}
     */
    boolean isRunning(String runId);

    /**
     * 执行一次结构化输出调用：把模型输出绑定到给定 JSON Schema 并返回解析结果。
     *
     * <p>默认实现抛出 {@link UnsupportedOperationException}，仅支持结构化输出的运行时需覆盖；
     * 该调用为同步语义，不经过异步 run 队列与 SSE。
     *
     * @param command 执行命令
     * @param schema  目标 JSON Schema（对象类型）
     * @return 结构化结果；失败时返回错误信号
     */
    default Mono<AgentStructuredResult> callStructured(AgentCommand command, JsonNode schema) {
        return Mono.error(new UnsupportedOperationException("当前运行时未实现结构化输出"));
    }
}
