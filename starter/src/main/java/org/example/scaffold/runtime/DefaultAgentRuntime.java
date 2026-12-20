package org.example.scaffold.runtime;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import io.agentscope.harness.agent.HarnessAgent;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.logging.LogContext;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentRuntime;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SynchronousSink;

/**
 * 默认 Agent 运行时实现：每次 run 创建独立 Agent，负责并发互斥、事件映射、取消与资源释放。
 *
 * <p>并发模型：
 * <ul>
 *   <li>同一 {@code runId} 只允许一个执行；</li>
 *   <li>同一 {@code sessionId} 默认只允许一个执行，避免并发写同一份 AgentState；</li>
 *   <li>互斥在订阅时登记，在流终止（完成、失败、取消）时释放。</li>
 * </ul>
 *
 * <p>取消模型：{@link #cancel(String)} 只发出中断信号，不直接改数据库状态；
 * run 的最终状态由 Worker 根据数据库 {@code cancel_requested} 与执行结果决定。
 */
@Slf4j
public class DefaultAgentRuntime implements AgentRuntime {

    private final AgentFactory agentFactory;
    private final AgentEventMapper eventMapper;
    private final ConcurrentMap<String, ActiveRun> activeRuns = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, String> sessionRuns = new ConcurrentHashMap<>();

    /**
     * 创建默认运行时。
     *
     * @param agentFactory Agent 工厂
     * @param eventMapper  SDK 事件映射器
     */
    public DefaultAgentRuntime(AgentFactory agentFactory, AgentEventMapper eventMapper) {
        this.agentFactory = agentFactory;
        this.eventMapper = eventMapper;
    }

    @Override
    public Flux<AgentRuntimeEvent> stream(AgentCommand command) {
        // 使用 defer 保证每次订阅才登记与创建 Agent，冷流可安全重试。
        // 把链路字段写入 Reactor Context，配合 ReactorLogContext 在异步线程回调时同步到 MDC。
        return Flux.defer(() -> startRun(command))
                .contextWrite(context -> context
                        .put(LogContext.TRACE_ID, command.traceId() == null ? "" : command.traceId())
                        .put(LogContext.RUN_ID, command.runId())
                        .put(LogContext.SESSION_ID, command.sessionId())
                        .put(LogContext.USER_ID, command.userId()));
    }

    @Override
    public boolean cancel(String runId) {
        ActiveRun active = activeRuns.get(runId);
        if (active == null) {
            return false;
        }
        active.cancelRequested = true;
        HarnessAgent agent = active.agent;
        if (agent == null) {
            // 尚未创建完成，执行线程会在创建后检查取消标记。
            return false;
        }
        try {
            agent.interrupt(active.context);
            log.info("[runtime] 已发送取消信号：runId={}，sessionId={}", runId, active.command.sessionId());
            return true;
        } catch (Exception e) {
            log.warn("[runtime] 取消信号发送失败：runId={}", runId, e);
            return false;
        }
    }

    @Override
    public boolean isRunning(String runId) {
        return activeRuns.containsKey(runId);
    }

    /** 登记并启动一次执行；所有失败都以 {@link AgentRuntimeEvent.Error} 结束，不向调用方抛异常。 */
    private Flux<AgentRuntimeEvent> startRun(AgentCommand command) {
        ActiveRun active = new ActiveRun(command);
        if (activeRuns.putIfAbsent(command.runId(), active) != null) {
            log.warn("[runtime] 重复执行被拒绝：runId={}", command.runId());
            return Flux.just(new AgentRuntimeEvent.Error(
                    command.runId(), "RUN_ALREADY_RUNNING", "该任务已在执行中"));
        }
        if (sessionRuns.putIfAbsent(command.sessionId(), command.runId()) != null) {
            activeRuns.remove(command.runId(), active);
            log.warn("[runtime] 会话并发执行被拒绝：runId={}，sessionId={}",
                    command.runId(), command.sessionId());
            return Flux.just(new AgentRuntimeEvent.Error(
                    command.runId(), "SESSION_BUSY", "当前会话已有任务在执行"));
        }

        HarnessAgent agent;
        try {
            agent = agentFactory.create(command);
        } catch (Exception e) {
            release(command, active);
            log.error("[runtime] Agent 创建失败：runId={}，sessionId={}",
                    command.runId(), command.sessionId(), e);
            return Flux.just(new AgentRuntimeEvent.Error(
                    command.runId(), "RUNTIME_INIT_FAILED", "Agent 初始化失败"));
        }
        active.agent = agent;

        // 创建后再次检查取消标记，覆盖“取消发生在创建期间”的窗口。
        if (active.cancelRequested) {
            release(command, active);
            return Flux.just(new AgentRuntimeEvent.Error(
                    command.runId(), "CANCELLED", "执行已取消"));
        }

        Msg input = new UserMessage(command.input());
        RunAccumulator accumulator = new RunAccumulator();

        Flux<AgentRuntimeEvent> body = agent.streamEvents(input, active.context)
                // 先映射为稳定事件，再补齐正文累计、工具耗时与最终正文。
                .handle((AgentEvent event, SynchronousSink<AgentRuntimeEvent> sink) ->
                        eventMapper.map(command, event).ifPresent(sink::next))
                .map(event -> enrich(event, accumulator))
                // 正常结束但 SDK 未发出 AgentEndEvent 时补一条终态事件。
                .concatWith(Flux.<AgentRuntimeEvent>defer(() -> {
                    if (accumulator.endEmitted) {
                        return Flux.empty();
                    }
                    accumulator.endEmitted = true;
                    return Flux.just(new AgentRuntimeEvent.End(
                            command.runId(), accumulator.replyId, accumulator.content.toString()));
                }));

        return body.onErrorResume(error -> {
                    boolean cancelled = active.cancelRequested;
                    if (cancelled) {
                        log.info("[runtime] 执行已取消：runId={}，sessionId={}",
                                command.runId(), command.sessionId());
                    } else {
                        log.error("[runtime] 执行失败：runId={}，sessionId={}",
                                command.runId(), command.sessionId(), error);
                    }
                    accumulator.endEmitted = true;
                    return Flux.just(new AgentRuntimeEvent.Error(
                            command.runId(),
                            cancelled ? "CANCELLED" : "RUNTIME_ERROR",
                            cancelled ? "执行已取消" : "Agent 执行失败"));
                })
                .doFinally(signal -> release(command, active));
    }

    /** 补齐映射器无法单独提供的信息：正文累计、工具耗时、最终正文与终态标记。 */
    private AgentRuntimeEvent enrich(AgentRuntimeEvent event, RunAccumulator accumulator) {
        if (event instanceof AgentRuntimeEvent.Content content) {
            accumulator.content.append(content.delta());
            return content;
        }
        if (event instanceof AgentRuntimeEvent.ToolStart toolStart) {
            accumulator.toolStartNanos.put(toolStart.toolCallId(), System.nanoTime());
            return toolStart;
        }
        if (event instanceof AgentRuntimeEvent.ToolEnd toolEnd) {
            Long startedAt = accumulator.toolStartNanos.remove(toolEnd.toolCallId());
            long durationMs = startedAt == null ? 0L : (System.nanoTime() - startedAt) / 1_000_000L;
            return new AgentRuntimeEvent.ToolEnd(
                    toolEnd.runId(), toolEnd.toolCallId(), toolEnd.name(), toolEnd.state(), durationMs);
        }
        if (event instanceof AgentRuntimeEvent.End end) {
            accumulator.endEmitted = true;
            accumulator.replyId = end.replyId();
            return new AgentRuntimeEvent.End(end.runId(), end.replyId(), accumulator.content.toString());
        }
        if (event instanceof AgentRuntimeEvent.Error) {
            accumulator.endEmitted = true;
        }
        return event;
    }

    /** 释放本次执行的并发占位与 Agent 资源；释放顺序保证不会误删其他执行。 */
    private void release(AgentCommand command, ActiveRun active) {
        activeRuns.remove(command.runId(), active);
        sessionRuns.remove(command.sessionId(), command.runId());
        HarnessAgent agent = active.agent;
        if (agent != null) {
            try {
                agent.close();
            } catch (Exception e) {
                log.warn("[runtime] Agent 资源释放失败：runId={}", command.runId(), e);
            }
        }
    }

    /** 单次执行的可变上下文，仅在对应事件流内部使用。 */
    private static final class ActiveRun {
        private final AgentCommand command;
        private final RuntimeContext context;
        private volatile HarnessAgent agent;
        private volatile boolean cancelRequested;

        private ActiveRun(AgentCommand command) {
            this.command = command;
            this.context = RuntimeContext.builder()
                    .sessionId(command.sessionId())
                    .userId(command.userId())
                    .put(RuntimeContextKeys.RUN_ID, command.runId())
                    .put(RuntimeContextKeys.SESSION_ID, command.sessionId())
                    .put(RuntimeContextKeys.USER_ID, command.userId())
                    .put(RuntimeContextKeys.TRACE_ID, command.traceId() == null ? "" : command.traceId())
                    .build();
        }
    }

    /** 单次执行的事件聚合状态（正文、工具开始时间、终态标记）。 */
    private static final class RunAccumulator {
        private final StringBuilder content = new StringBuilder();
        private final Map<String, Long> toolStartNanos = new HashMap<>();
        private boolean endEmitted;
        private String replyId;
    }
}
