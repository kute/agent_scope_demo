package org.example.scaffold.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ConfirmResult;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.DataBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultMessage;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.harness.agent.HarnessAgent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.logging.LogContext;
import org.example.scaffold.runtime.contract.AgentAttachment;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentConfirmation;
import org.example.scaffold.runtime.contract.AgentExternalExecutionResult;
import org.example.scaffold.runtime.contract.AgentPendingToolCall;
import org.example.scaffold.runtime.contract.RequestToolProvider;
import org.example.scaffold.runtime.contract.AgentRuntime;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import org.example.scaffold.runtime.contract.AgentStructuredResult;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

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
    private final ReActTraceCollector traceCollector;
    /** 待确认工具调用查询（可选）：为空表示不启用 HITL 前置校验。 */
    private final PendingConfirmationService pendingConfirmationService;
    /** 待外部执行工具查询（可选）：为空表示不校验外部执行挂起状态。 */
    private final PendingExternalExecutionService pendingExternalExecutionService;
    /** 请求级工具提供方（可选）。 */
    private final List<RequestToolProvider> requestToolProviders;
    private final ConcurrentMap<String, ActiveRun> activeRuns = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, String> sessionRuns = new ConcurrentHashMap<>();

    /**
     * 创建默认运行时（使用独立的追踪收集器，主要用于测试）。
     *
     * @param agentFactory Agent 工厂
     * @param eventMapper  SDK 事件映射器
     */
    public DefaultAgentRuntime(AgentFactory agentFactory, AgentEventMapper eventMapper) {
        this(agentFactory, eventMapper, new ReActTraceCollector(), null);
    }

    /**
     * 创建默认运行时。
     *
     * @param agentFactory   Agent 工厂
     * @param eventMapper    SDK 事件映射器
     * @param traceCollector ReAct 过程追踪侧通道收集器（与追踪中间件共用同一实例）
     */
    public DefaultAgentRuntime(
            AgentFactory agentFactory,
            AgentEventMapper eventMapper,
            ReActTraceCollector traceCollector) {
        this(agentFactory, eventMapper, traceCollector, null);
    }

    /**
     * 创建默认运行时（启用 HITL 待确认校验）。
     *
     * @param agentFactory               Agent 工厂
     * @param eventMapper                SDK 事件映射器
     * @param traceCollector             ReAct 过程追踪侧通道收集器（与追踪中间件共用同一实例）
     * @param pendingConfirmationService 待确认工具调用查询服务，可为空
     */
    public DefaultAgentRuntime(
            AgentFactory agentFactory,
            AgentEventMapper eventMapper,
            ReActTraceCollector traceCollector,
            PendingConfirmationService pendingConfirmationService) {
        this(agentFactory, eventMapper, traceCollector, pendingConfirmationService, null, List.of());
    }

    /**
     * 创建默认运行时（启用 HITL 与外部执行工具检查、请求级工具提供方）。
     *
     * @param agentFactory                    Agent 工厂
     * @param eventMapper                     SDK 事件映射器
     * @param traceCollector                  ReAct 过程追踪侧通道收集器
     * @param pendingConfirmationService      待确认工具调用查询服务，可为空
     * @param pendingExternalExecutionService 待外部执行工具查询服务，可为空
     * @param requestToolProviders            请求级工具提供方列表，可为空
     */
    public DefaultAgentRuntime(
            AgentFactory agentFactory,
            AgentEventMapper eventMapper,
            ReActTraceCollector traceCollector,
            PendingConfirmationService pendingConfirmationService,
            PendingExternalExecutionService pendingExternalExecutionService,
            List<RequestToolProvider> requestToolProviders) {
        this.agentFactory = agentFactory;
        this.eventMapper = eventMapper;
        this.traceCollector = traceCollector;
        this.pendingConfirmationService = pendingConfirmationService;
        this.pendingExternalExecutionService = pendingExternalExecutionService;
        this.requestToolProviders = requestToolProviders == null ? List.of() : List.copyOf(requestToolProviders);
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
        ActiveRun active = createActive(command);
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

        // HITL 前置校验：会话若存在等待确认的工具调用，必须携带确认决定才能继续。
        InputResolution resolution = resolveInput(command);
        if (resolution.input() == null) {
            release(command, active);
            return Flux.fromIterable(resolution.failure());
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

        Msg input = resolution.input();
        RunAccumulator accumulator = new RunAccumulator();

        Flux<AgentRuntimeEvent> body = agent.streamEvents(input, active.context)
                // 先排出侧通道里的 ReAct 追踪事件（提示词注入 / 上下文注入），再映射 SDK 事件，
                // 保证追踪事件不会晚于其对应的模型输出。
                // 注意：一次 SDK 事件可能对应多条追踪事件，而 handle 的 SynchronousSink 只允许发一个值，
                // 因此用 concatMap 按顺序展开成多条（同时保持事件先后顺序）。
                .concatMap(event -> {
                    List<AgentRuntimeEvent> batch = new ArrayList<>(traceCollector.drain(command.runId()));
                    eventMapper.map(command, event).ifPresent(batch::add);
                    return Flux.fromIterable(batch);
                })
                .map(event -> enrich(event, accumulator))
                // 正常结束但 SDK 未发出 AgentEndEvent 时补一条终态事件。
                .concatWith(Flux.<AgentRuntimeEvent>defer(() -> {
                    List<AgentRuntimeEvent> tail = traceCollector.drain(command.runId());
                    if (accumulator.endEmitted) {
                        return Flux.fromIterable(tail);
                    }
                    accumulator.endEmitted = true;
                    return Flux.fromIterable(tail)
                            .concatWith(Flux.just(new AgentRuntimeEvent.End(
                                    command.runId(), accumulator.replyId,
                                    accumulator.content.toString())));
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
                .doFinally(signal -> {
                    logTokenSummary(command, accumulator);
                    traceCollector.clear(command.runId());
                    release(command, active);
                });
    }

    /**
     * 解析本次 run 的输入消息。
     *
     * <p>处理三种情况：
     * <ul>
     *   <li>会话存在待确认工具调用且携带确认决定 → 构造只含确认结果的恢复消息；</li>
     *   <li>会话存在待确认工具调用但未携带确认决定 → 不调用 Agent，直接返回待确认清单与错误事件，
     *       避免 SDK 抛出 {@code IllegalStateException} 让整个会话不可用；</li>
     *   <li>无待确认 → 走普通（可多模态）输入消息。</li>
     * </ul>
     *
     * @param command 执行命令
     * @return 输入解析结果；{@code input} 为空表示本次执行以失败事件结束
     */
    private InputResolution resolveInput(AgentCommand command) {
        List<ToolUseBlock> asking = pendingConfirmationService == null
                ? List.of()
                : pendingConfirmationService.askingBlocks(command.userId(), command.sessionId());
        if (asking.isEmpty()) {
            if (!command.confirmations().isEmpty()) {
                log.warn("[confirm] 收到确认决定但会话没有待确认工具调用：runId={}，sessionId={}",
                        command.runId(), command.sessionId());
                return InputResolution.failed(new AgentRuntimeEvent.Error(
                        command.runId(),
                        "CONFIRMATION_NOT_PENDING",
                        "没有等待确认的工具调用，可能已被处理"));
            }
            InputResolution external = resolveExternalExecution(command);
            if (external != null) {
                return external;
            }
            return InputResolution.of(buildInputMessage(command));
        }
        if (command.confirmations().isEmpty()) {
            log.warn("[confirm] 会话存在待确认工具调用但请求未携带确认决定：runId={}，sessionId={}，pending={}",
                    command.runId(), command.sessionId(), asking.size());
            return InputResolution.failed(
                    new AgentRuntimeEvent.ConfirmRequired(
                            command.runId(), PendingToolCalls.toContract(asking)),
                    new AgentRuntimeEvent.Error(
                            command.runId(),
                            "CONFIRMATION_REQUIRED",
                            "当前会话有等待确认的工具调用，请先允许或拒绝"));
        }
        try {
            return InputResolution.of(buildConfirmationMessage(command, asking));
        } catch (IllegalArgumentException e) {
            log.warn("[confirm] 确认决定校验失败：runId={}，sessionId={}，error={}",
                    command.runId(), command.sessionId(), e.getMessage());
            return InputResolution.failed(new AgentRuntimeEvent.Error(
                    command.runId(), "CONFIRMATION_INVALID", e.getMessage()));
        }
    }

    /**
     * 处理外部执行工具暂停/恢复：有待外部执行调用时必须携带对应的结果才能继续。
     *
     * @param command 执行命令
     * @return 外部执行恢复结果；无外部执行待处理时返回 {@code null}
     */
    private InputResolution resolveExternalExecution(AgentCommand command) {
        PendingExternalExecutionService.Snapshot snapshot = pendingExternalExecutionService == null
                ? PendingExternalExecutionService.Snapshot.empty()
                : pendingExternalExecutionService.pending(command.userId(), command.sessionId());
        if (snapshot.hasPending()) {
            if (command.externalExecutions().isEmpty()) {
                log.warn("[external] 会话存在等待外部执行的工具调用但请求未携带结果：runId={}，sessionId={}，pending={}",
                        command.runId(), command.sessionId(), snapshot.calls().size());
                List<AgentPendingToolCall> pending = snapshot.calls().stream()
                        .map(PendingToolCalls::toContract)
                        .toList();
                return InputResolution.failed(
                        new AgentRuntimeEvent.ExternalExecutionRequired(
                                command.runId(), snapshot.replyId(), pending),
                        new AgentRuntimeEvent.Error(
                                command.runId(),
                                "EXTERNAL_EXECUTION_REQUIRED",
                                "当前会话有等待外部执行的工具调用，请提交执行结果"));
            }
            try {
                return InputResolution.of(buildExternalExecutionMessage(command, snapshot));
            } catch (IllegalArgumentException e) {
                log.warn("[external] 外部执行结果校验失败：runId={}，sessionId={}，error={}",
                        command.runId(), command.sessionId(), e.getMessage());
                return InputResolution.failed(new AgentRuntimeEvent.Error(
                        command.runId(), "EXTERNAL_EXECUTION_INVALID", e.getMessage()));
            }
        }
        if (!command.externalExecutions().isEmpty()) {
            log.warn("[external] 收到外部执行结果但会话没有待外部执行工具调用：runId={}，sessionId={}",
                    command.runId(), command.sessionId());
            return InputResolution.failed(new AgentRuntimeEvent.Error(
                    command.runId(),
                    "EXTERNAL_EXECUTION_NOT_PENDING",
                    "没有等待外部执行的工具调用，可能已被处理"));
        }
        return null;
    }

    /**
     * 构造外部执行恢复消息：把外部执行结果封装为 SDK 可识别的 ToolResultBlock 列表。
     *
     * @param command  执行命令
     * @param snapshot 待外部执行快照
     * @return 恢复消息
     * @throws IllegalArgumentException 结果引用未知/重复或缺少待执行调用
     */
    static Msg buildExternalExecutionMessage(
            AgentCommand command, PendingExternalExecutionService.Snapshot snapshot) {
        Map<String, ToolUseBlock> pendingById = new HashMap<>();
        for (ToolUseBlock block : snapshot.calls()) {
            pendingById.put(block.getId(), block);
        }
        Map<String, AgentExternalExecutionResult> provided = new HashMap<>();
        for (AgentExternalExecutionResult result : command.externalExecutions()) {
            if (!pendingById.containsKey(result.toolCallId())) {
                throw new IllegalArgumentException(
                        "外部执行结果引用了不存在或非等待中的工具调用：" + result.toolCallId());
            }
            if (provided.put(result.toolCallId(), result) != null) {
                throw new IllegalArgumentException("重复的外部执行结果：" + result.toolCallId());
            }
        }
        if (provided.size() != pendingById.size()) {
            throw new IllegalArgumentException("外部执行结果未覆盖全部等待中的工具调用");
        }
        List<ToolResultBlock> blocks = new ArrayList<>(pendingById.size());
        for (ToolUseBlock block : snapshot.calls()) {
            AgentExternalExecutionResult result = provided.get(block.getId());
            String name = result.name() == null ? block.getName() : result.name();
            blocks.add(ToolResultBlock.builder()
                    .id(block.getId())
                    .name(name)
                    .output(List.of(TextBlock.builder().text(result.output()).build()))
                    .state(result.success() ? ToolResultState.SUCCESS : ToolResultState.ERROR)
                    .build());
        }
        Map<String, Object> metadata = new HashMap<>();
        if (snapshot.replyId() != null && !snapshot.replyId().isBlank()) {
            metadata.put(Msg.METADATA_EXTERNAL_EXECUTION_REQUEST_REPLY_ID, snapshot.replyId());
        }
        return ToolResultMessage.builder()
                .results(blocks)
                .metadata(metadata)
                .build();
    }

    /** 创建本次执行的上下文并注入请求级工具配置。 */
    private ActiveRun createActive(AgentCommand command) {
        ActiveRun active = new ActiveRun(command);
        active.context.setToolRequestConfig(
                RequestToolConfigFactory.resolve(command, requestToolProviders));
        return active;
    }

    /**
     * 构造 HITL 恢复消息：只携带确认结果，不带用户正文。
     *
     * <p>SDK 在恢复分支只提取 {@code agentscope_confirm_results}，不会把消息写入上下文，
     * 因此这里刻意不带文本块，避免状态变化时把说明文案误写入会话上下文。
     *
     * @param command 执行命令
     * @param asking  会话中处于 ASKING 状态的工具调用
     * @return 恢复消息
     * @throws IllegalArgumentException 确认决定引用了不存在/重复的工具调用
     */
    static Msg buildConfirmationMessage(AgentCommand command, List<ToolUseBlock> asking) {
        Map<String, ToolUseBlock> byId = new HashMap<>();
        for (ToolUseBlock block : asking) {
            byId.put(block.getId(), block);
        }
        List<ConfirmResult> results = new ArrayList<>(command.confirmations().size());
        Set<String> seen = new HashSet<>();
        for (AgentConfirmation confirmation : command.confirmations()) {
            ToolUseBlock block = byId.get(confirmation.toolCallId());
            if (block == null) {
                throw new IllegalArgumentException(
                        "确认结果引用了不存在或非待确认的工具调用：" + confirmation.toolCallId());
            }
            if (!seen.add(confirmation.toolCallId())) {
                throw new IllegalArgumentException("重复的工具调用确认：" + confirmation.toolCallId());
            }
            results.add(confirmation.confirmed()
                    ? new ConfirmResult(true, block)
                    : new ConfirmResult(false, block, null, denialReason(confirmation)));
        }
        return UserMessage.builder()
                .metadata(Map.of(Msg.METADATA_CONFIRM_RESULTS, List.copyOf(results)))
                .build();
    }

    /** 拒绝原因：用户未填写时给出默认说明，便于模型理解工具为何没有执行。 */
    private static String denialReason(AgentConfirmation confirmation) {
        String reason = confirmation.reason();
        return reason == null || reason.isBlank() ? "用户拒绝执行该工具调用" : reason;
    }

    /** 输入解析结果：成功时只带消息，失败时只带需要立即发出的事件。 */
    private record InputResolution(Msg input, List<AgentRuntimeEvent> failure) {

        private static InputResolution of(Msg input) {
            return new InputResolution(input, List.of());
        }

        private static InputResolution failed(AgentRuntimeEvent... events) {
            return new InputResolution(null, List.of(events));
        }
    }

    /**
     * 构建本次 run 的用户输入消息：无附件时退化为纯文本消息；带附件时组装多模态消息。
     *
     * <p>映射规则：
     * <ul>
     *   <li>输入文本始终作为第一个文本块，保证「仅发送附件」时模型也知道用户没有额外说明；</li>
     *   <li>图片附件 → {@code ImageBlock(Base64Source)}；音频 / 视频附件 → {@code DataBlock(Base64Source)}；</li>
     *   <li>其余附件 → 文本块（上游已把文本类附件截断内联，或给出「不支持解析」的说明）。</li>
     * </ul>
     *
     * @param command 执行命令
     * @return 用户消息
     */
    static Msg buildInputMessage(AgentCommand command) {
        List<AgentAttachment> attachments = command.attachments();
        if (attachments == null || attachments.isEmpty()) {
            return new UserMessage(command.input());
        }
        List<ContentBlock> blocks = new ArrayList<>(attachments.size() + 1);
        blocks.add(TextBlock.builder().text(command.input()).build());
        for (AgentAttachment attachment : attachments) {
            if (attachment.hasBinaryMediaData()) {
                Base64Source source = Base64Source.builder()
                        .data(attachment.base64Data())
                        .mediaType(attachment.mediaType())
                        .build();
                if (attachment.isImage()) {
                    blocks.add(ImageBlock.builder().source(source).build());
                } else {
                    blocks.add(DataBlock.builder()
                            .source(source)
                            .name(attachment.name())
                            .build());
                }
            } else if (attachment.textContent() != null && !attachment.textContent().isBlank()) {
                blocks.add(TextBlock.builder().text(attachment.textContent()).build());
            }
        }
        return new UserMessage(blocks.toArray(new ContentBlock[0]));
    }

    /** 补齐映射器无法单独提供的信息：正文累计、工具耗时、token 累计、最终正文与终态标记。 */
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
        if (event instanceof AgentRuntimeEvent.Usage usage) {
            return accumulateUsage(usage, accumulator);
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

    /** 累计 token 用量并输出 [token] 日志；日志只含数值，不含任何正文。 */
    private AgentRuntimeEvent accumulateUsage(
            AgentRuntimeEvent.Usage usage, RunAccumulator accumulator) {
        int callIndex = accumulator.usageCalls.incrementAndGet();
        accumulator.inputTokens += usage.inputTokens();
        accumulator.outputTokens += usage.outputTokens();
        accumulator.cachedTokens += usage.cachedTokens();
        accumulator.cacheCreationTokens += usage.cacheCreationTokens();
        accumulator.reasoningTokens += usage.reasoningTokens();
        accumulator.toolUsePromptTokens += usage.toolUsePromptTokens();
        accumulator.totalTokens += usage.totalTokens();
        log.info("[token] 模型调用用量：runId={}，call={}，input={}，output={}，cached={}，cacheCreation={}，"
                        + "reasoning={}，toolUsePrompt={}，total={}",
                usage.runId(), callIndex, usage.inputTokens(), usage.outputTokens(),
                usage.cachedTokens(), usage.cacheCreationTokens(), usage.reasoningTokens(),
                usage.toolUsePromptTokens(), usage.totalTokens());
        return new AgentRuntimeEvent.Usage(
                usage.runId(),
                callIndex,
                usage.inputTokens(),
                usage.outputTokens(),
                usage.cachedTokens(),
                usage.cacheCreationTokens(),
                usage.reasoningTokens(),
                usage.toolUsePromptTokens(),
                usage.totalTokens(),
                accumulator.inputTokens,
                accumulator.outputTokens,
                accumulator.totalTokens);
    }

    /** run 结束时输出 token 汇总日志；无模型调用时也输出一条，便于确认链路完整。 */
    private void logTokenSummary(AgentCommand command, RunAccumulator accumulator) {
        log.info("[token] run 汇总：runId={}，sessionId={}，calls={}，input={}，output={}，cached={}，"
                        + "cacheCreation={}，reasoning={}，toolUsePrompt={}，total={}",
                command.runId(), command.sessionId(), accumulator.usageCalls.get(),
                accumulator.inputTokens, accumulator.outputTokens, accumulator.cachedTokens,
                accumulator.cacheCreationTokens, accumulator.reasoningTokens,
                accumulator.toolUsePromptTokens, accumulator.totalTokens);
    }


    /**
     * 执行结构化输出调用：复用 Agent 工厂、会话互斥与 HITL 前置校验，走官方
     * {@code HarnessAgent.call(msgs, JsonNode, RuntimeContext)} 路径并提取解析结果。
     *
     * <p>该路径不产生流式事件，也不经过 Kafka run 队列；执行结束后立即释放 Agent 资源。
     */
    @Override
    public Mono<AgentStructuredResult> callStructured(AgentCommand command, JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            return Mono.error(new IllegalArgumentException("结构化输出的 schema 必须是 JSON 对象"));
        }
        return Mono.defer(() -> {
            ActiveRun active = createActive(command);
            if (activeRuns.putIfAbsent(command.runId(), active) != null) {
                return Mono.error(new IllegalStateException("该任务已在执行中"));
            }
            if (sessionRuns.putIfAbsent(command.sessionId(), command.runId()) != null) {
                activeRuns.remove(command.runId(), active);
                return Mono.error(new IllegalStateException("当前会话已有任务在执行"));
            }
            InputResolution resolution = resolveInput(command);
            if (resolution.input() == null) {
                release(command, active);
                String message = resolution.failure().stream()
                        .filter(AgentRuntimeEvent.Error.class::isInstance)
                        .map(e -> ((AgentRuntimeEvent.Error) e).message())
                        .findFirst()
                        .orElse("输入校验失败");
                return Mono.error(new IllegalStateException(message));
            }
            HarnessAgent agent;
            try {
                agent = agentFactory.create(command);
            } catch (Exception e) {
                release(command, active);
                log.error("[runtime] 结构化输出创建 Agent 失败：runId={}，sessionId={}",
                        command.runId(), command.sessionId(), e);
                return Mono.error(new IllegalStateException("Agent 初始化失败", e));
            }
            active.agent = agent;
            if (active.cancelRequested) {
                release(command, active);
                return Mono.error(new IllegalStateException("执行已取消"));
            }
            Msg input = resolution.input();
            return agent.call(List.of(input), schema, active.context)
                    .map(msg -> {
                        if (!msg.hasStructuredData()) {
                            throw new IllegalStateException("模型未返回结构化数据");
                        }
                        return new AgentStructuredResult(
                                command.runId(), msg.getId(), msg.getStructuredData(false));
                    })
                    .doFinally(signal -> release(command, active));
        });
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

    /** 单次执行的事件聚合状态（正文、工具开始时间、token 累计、终态标记）。 */
    private static final class RunAccumulator {
        private final StringBuilder content = new StringBuilder();
        private final Map<String, Long> toolStartNanos = new HashMap<>();
        private final java.util.concurrent.atomic.AtomicInteger usageCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        private long inputTokens;
        private long outputTokens;
        private long cachedTokens;
        private long cacheCreationTokens;
        private long reasoningTokens;
        private long toolUsePromptTokens;
        private long totalTokens;
        private boolean endEmitted;
        private String replyId;
    }
}
