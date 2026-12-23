package org.example.scaffold.chat.worker;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.attachment.AttachmentMetadataCodec;
import org.example.scaffold.attachment.AttachmentRef;
import org.example.scaffold.attachment.AttachmentService;
import org.example.scaffold.chat.event.RunContextItem;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventLog;
import org.example.scaffold.chat.event.RunEventPublisher;
import org.example.scaffold.chat.event.RunPendingToolCall;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.chat.queue.RunCommandHandler;
import org.example.scaffold.chat.run.RunInputMetadataCodec;
import org.example.scaffold.chat.run.RunStatus;
import org.example.scaffold.common.logging.LogContext;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.persistence.message.ConversationMessage;
import org.example.scaffold.persistence.message.ConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.runtime.contract.AgentAttachment;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentRuntime;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import reactor.core.Disposable;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

/**
 * Worker 主流程：消费任务命令、通过数据库 CAS 领取 run、驱动 {@link AgentRuntime} 执行并落终态。
 *
 * <p>关键约定：
 * <ul>
 *   <li>{@link #handle(RunCommand)} 在消费线程上只做 DB 幂等领取与提交执行，实际执行在独立有界线程池中运行，
 *       不占用 Kafka 消费线程与 Netty 事件循环；重复/过期命令由 {@code QUEUED -> RUNNING} CAS 忽略；</li>
 *   <li>执行期间按配置续租；续租失败或轮询发现数据库租约/状态变化立即取消本地执行流（fencing）；</li>
 *   <li>每 ≤1s 轮询数据库 {@code cancel_requested}，收到取消后调用 {@link AgentRuntime#cancel(String)} 并落
 *       {@code CANCELLED}，保存已产生的非空部分输出；</li>
 *   <li>run 级超时触发取消并落 {@code FAILED / RUN_TIMEOUT}；</li>
 *   <li>终态顺序固定为：保存输出消息 → DB CAS 终态 → 写入终态事件；终态事件写入失败由 SSE 数据库兜底补齐；</li>
 *   <li>日志只输出 runId/sessionId/attempt/耗时等低敏信息，不输出用户输入或模型输出正文。</li>
 * </ul>
 */
@Slf4j
public class RunWorker implements RunCommandHandler, AutoCloseable {

    /** 等待执行完成时的轮询切片，保证取消/超时/续租及时响应。 */
    private static final long POLL_SLICE_MS = 100L;

    /** 数据库取消标记轮询间隔（≤1s）。 */
    private static final long CANCEL_POLL_INTERVAL_MS = 250L;

    /** 取消时等待运行时自然收敛的最长时间，超时后强制释放订阅。 */
    private static final long CANCEL_GRACE_MS = 150L;

    /** 事件写入最大尝试次数（首次 + 2 次重试）。 */
    private static final int EVENT_APPEND_ATTEMPTS = 3;

    private final AgentRunStore runStore;
    private final ConversationMessageStore messageStore;
    private final AgentRuntime agentRuntime;
    private final RunEventLog eventLog;
    private final RunEventPublisher eventPublisher;
    private final RunProperties properties;
    private final RunMetrics metrics;
    private final RunLeaseManager leaseManager;
    private final Clock clock;
    /** 附件服务（可选）：为空时忽略输入消息携带的附件。 */
    private final AttachmentService attachmentService;
    private final String workerId;
    private final ExecutorService executor;
    private final Semaphore slots;
    private final ConcurrentHashMap<String, ActiveExecution> activeExecutions = new ConcurrentHashMap<>();
    private final Object idleMonitor = new Object();
    private final AtomicBoolean accepting = new AtomicBoolean(true);

    /**
     * 创建 Worker（使用系统时钟、自动生成实例标识与默认并发度）。
     *
     * @param runStore       run 存储
     * @param messageStore   会话消息存储
     * @param agentRuntime   Agent 运行时
     * @param eventLog       事件日志
     * @param eventPublisher 事件聚合发布器
     * @param properties     run 配置
     * @param metrics        指标门面
     * @param leaseManager   租约管理器
     */
    public RunWorker(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            AgentRuntime agentRuntime,
            RunEventLog eventLog,
            RunEventPublisher eventPublisher,
            RunProperties properties,
            RunMetrics metrics,
            RunLeaseManager leaseManager) {
        this(runStore, messageStore, agentRuntime, eventLog, eventPublisher, properties,
                metrics, leaseManager, Clock.systemUTC(), defaultWorkerId(), null);
    }

    /**
     * 创建 Worker（可注入时钟与实例标识，便于测试）。
     *
     * @param runStore       run 存储
     * @param messageStore   会话消息存储
     * @param agentRuntime   Agent 运行时
     * @param eventLog       事件日志
     * @param eventPublisher 事件聚合发布器
     * @param properties     run 配置
     * @param metrics        指标门面，可为空
     * @param leaseManager   租约管理器
     * @param clock          时钟
     * @param workerId       Worker 实例标识
     */
    public RunWorker(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            AgentRuntime agentRuntime,
            RunEventLog eventLog,
            RunEventPublisher eventPublisher,
            RunProperties properties,
            RunMetrics metrics,
            RunLeaseManager leaseManager,
            Clock clock,
            String workerId) {
        this(runStore, messageStore, agentRuntime, eventLog, eventPublisher, properties,
                metrics, leaseManager, clock, workerId, null);
    }

    /**
     * 创建 Worker（可注入时钟、实例标识与附件服务）。
     *
     * @param runStore          run 存储
     * @param messageStore      会话消息存储
     * @param agentRuntime      Agent 运行时
     * @param eventLog          事件日志
     * @param eventPublisher    事件聚合发布器
     * @param properties        run 配置
     * @param metrics           指标门面，可为空
     * @param leaseManager      租约管理器
     * @param clock             时钟
     * @param workerId          Worker 实例标识
     * @param attachmentService 附件服务，可为空
     */
    public RunWorker(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            AgentRuntime agentRuntime,
            RunEventLog eventLog,
            RunEventPublisher eventPublisher,
            RunProperties properties,
            RunMetrics metrics,
            RunLeaseManager leaseManager,
            Clock clock,
            String workerId,
            AttachmentService attachmentService) {
        if (runStore == null
                || messageStore == null
                || agentRuntime == null
                || eventLog == null
                || eventPublisher == null
                || properties == null
                || leaseManager == null
                || clock == null) {
            throw new IllegalArgumentException("RunWorker 依赖不能为空");
        }
        this.runStore = runStore;
        this.messageStore = messageStore;
        this.agentRuntime = agentRuntime;
        this.eventLog = eventLog;
        this.eventPublisher = eventPublisher;
        this.properties = properties;
        this.metrics = metrics == null ? new RunMetrics() : metrics;
        this.leaseManager = leaseManager;
        this.clock = clock;
        this.attachmentService = attachmentService;
        this.workerId = workerId == null || workerId.isBlank() ? defaultWorkerId() : workerId.trim();
        int concurrency = Math.max(1, properties.getKafka().getConsumerConcurrency());
        this.executor = Executors.newFixedThreadPool(concurrency, runnable -> {
            Thread thread = new Thread(runnable, "run-worker-exec-" + this.workerId);
            thread.setDaemon(true);
            return thread;
        });
        this.slots = new Semaphore(concurrency);
    }

    /** 生成默认 Worker 实例标识（主机名 + 进程号 + 短随机串）。 */
    public static String defaultWorkerId() {
        String host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) {
            try {
                host = java.net.InetAddress.getLocalHost().getHostName();
            } catch (Exception e) {
                host = "worker";
            }
        }
        return host + "-" + ProcessHandle.current().pid() + "-"
                + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 当前 Worker 实例标识。 */
    public String workerId() {
        return workerId;
    }

    @Override
    public void handle(RunCommand command) {
        if (command == null) {
            return;
        }
        if (!accepting.get()) {
            log.info("[worker] 正在下线，暂不领取新命令：runId={}，workerId={}",
                    command.runId(), workerId);
            return;
        }
        AgentRunRecord run;
        try {
            run = runStore.findById(command.runId()).orElse(null);
        } catch (RuntimeException e) {
            log.error("[worker] 查询命令对应 run 失败：runId={}，error={}",
                    command.runId(), e.getClass().getSimpleName());
            return;
        }
        if (run == null) {
            log.warn("[worker] 忽略未知 run 的命令：runId={}，sessionId={}",
                    command.runId(), command.sessionId());
            return;
        }
        if (run.status().isTerminal()) {
            log.debug("[worker] 忽略已终态 run 的重复命令：runId={}，status={}",
                    run.runId(), run.status());
            return;
        }
        if (run.status() != RunStatus.QUEUED) {
            log.debug("[worker] 忽略已被领取 run 的重复命令：runId={}，status={}，attempt={}",
                    run.runId(), run.status(), run.attempt());
            return;
        }
        if (activeExecutions.containsKey(run.runId())) {
            log.debug("[worker] 忽略本地正在执行 run 的重复命令：runId={}", run.runId());
            return;
        }
        if (!slots.tryAcquire()) {
            log.warn("[worker] 执行并发已满，暂不领取命令（等待 Reaper 重投）：runId={}", run.runId());
            return;
        }
        long now = clock.millis();
        long leaseUntil = leaseManager.newLeaseUntil(now);
        boolean claimed;
        try {
            claimed = runStore.markRunning(run.runId(), workerId, leaseUntil, now);
        } catch (RuntimeException e) {
            slots.release();
            log.error("[worker] 领取 run 失败：runId={}，error={}",
                    run.runId(), e.getClass().getSimpleName());
            return;
        }
        if (!claimed) {
            slots.release();
            log.debug("[worker] CAS 领取失败（已终态/已被其他 Worker 领取/次数耗尽）：runId={}",
                    run.runId());
            return;
        }
        AgentRunRecord running;
        try {
            running = runStore.findById(run.runId()).orElse(null);
        } catch (RuntimeException e) {
            running = null;
        }
        if (running == null
                || running.status() != RunStatus.RUNNING
                || !workerId.equals(running.leaseOwner())
                || running.attempt() <= 0) {
            slots.release();
            log.warn("[worker] 领取后校验失败，放弃本地执行：runId={}", run.runId());
            return;
        }
        metrics.recordQueueDuration(Duration.ofMillis(Math.max(0L, now - run.createdAt())));
        ActiveExecution active = new ActiveExecution(running, command.traceId(), now);
        activeExecutions.put(run.runId(), active);
        try {
            executor.submit(() -> executeSafely(active));
        } catch (RejectedExecutionException e) {
            activeExecutions.remove(run.runId(), active);
            slots.release();
            markReleasedForRedelivery(active);
            log.error("[worker] 执行线程池已关闭，释放租约等待重投：runId={}", run.runId());
        }
    }

    private void executeSafely(ActiveExecution active) {
        Map<String, String> mdcFields = Map.of(
                LogContext.TRACE_ID, active.traceId == null ? "" : active.traceId,
                LogContext.RUN_ID, active.runId,
                LogContext.SESSION_ID, active.sessionId,
                LogContext.USER_ID, active.userId);
        try (LogContext.Scope ignored = LogContext.open(mdcFields)) {
            try {
                if (active.abandoned) {
                    return;
                }
                execute(active);
            } catch (Throwable error) {
                log.error("[worker] run 执行出现未预期异常：runId={}，attempt={}",
                        active.runId, active.attempt, error);
                if (!active.abandoned) {
                    try {
                        finalizeFailure(active, "RUNTIME_ERROR", "任务执行出现内部错误");
                    } catch (RuntimeException e) {
                        log.error("[worker] 未预期异常后写入失败终态失败：runId={}", active.runId, e);
                    }
                }
            } finally {
                activeExecutions.remove(active.runId, active);
                slots.release();
                synchronized (idleMonitor) {
                    idleMonitor.notifyAll();
                }
            }
        }
    }

    /**
     * 解析输入消息携带的附件，转换为运行时可消费的多模态载荷。
     *
     * <p>表示方式：
     * <ul>
     *   <li>图片 → Base64 数据，由运行时构造 {@code ImageBlock}；</li>
     *   <li>文本类 → 截断后内联为文本块；</li>
     *   <li>其余类型 → 只给出名称/类型/大小说明，避免把无法解析的二进制塞进模型输入。</li>
     * </ul>
     * 未装配附件服务时忽略附件（仅记录告警），保证既有链路不受影响。
     */
    private List<AgentAttachment> resolveAttachments(ActiveExecution active, ConversationMessage inputMessage) {
        List<AttachmentRef> refs = AttachmentMetadataCodec.decode(inputMessage.metadataJson());
        if (refs.isEmpty()) {
            return List.of();
        }
        if (attachmentService == null) {
            log.warn("[worker] 输入携带附件但未装配附件服务，已忽略：runId={}，attachments={}",
                    active.runId, refs.size());
            return List.of();
        }
        List<AgentAttachment> attachments = new ArrayList<>(refs.size());
        for (AttachmentRef ref : refs) {
            AttachmentService.ResolvedAttachment resolved = attachmentService.load(active.userId, ref.id());
            attachments.add(toAgentAttachment(resolved));
        }
        log.info("[worker] 已加载输入附件：runId={}，attachments={}", active.runId, attachments.size());
        return List.copyOf(attachments);
    }

    /** 把已解析附件转换为运行时载荷。 */
    private AgentAttachment toAgentAttachment(AttachmentService.ResolvedAttachment resolved) {
        AttachmentRef ref = resolved.ref();
        if (ref.isBinaryMedia()) {
            return new AgentAttachment(
                    ref.name(),
                    ref.mediaType(),
                    Base64.getEncoder().encodeToString(resolved.data()),
                    null);
        }
        String header = "【附件：" + ref.name() + "（" + ref.mediaType() + "，" + ref.size() + " 字节）】";
        if (AttachmentService.isInlineText(ref.mediaType())) {
            int maxChars = attachmentService.inlineTextMaxChars();
            String text = resolved.asText();
            boolean truncated = text.length() > maxChars;
            String body = truncated ? text.substring(0, maxChars) : text;
            return new AgentAttachment(
                    ref.name(),
                    ref.mediaType(),
                    null,
                    header + "\n" + body + (truncated ? "\n…（内容已截断）" : ""));
        }
        return new AgentAttachment(
                ref.name(),
                ref.mediaType(),
                null,
                header + "当前不支持解析该格式的内容，如需分析请说明期望的处理方式。");
    }

    private void execute(ActiveExecution active) {
        ConversationMessage inputMessage;
        try {
            inputMessage = messageStore.findById(active.inputMessageId).orElse(null);
        } catch (RuntimeException e) {
            log.error("[worker] 读取输入消息失败：runId={}，error={}",
                    active.runId, e.getClass().getSimpleName());
            finalizeFailure(active, "INPUT_MESSAGE_UNAVAILABLE", "读取任务输入失败");
            return;
        }
        if (inputMessage == null || inputMessage.content() == null || inputMessage.content().isBlank()) {
            finalizeFailure(active, "INPUT_MESSAGE_MISSING", "任务输入消息不存在");
            return;
        }
        List<AgentAttachment> attachments;
        try {
            attachments = resolveAttachments(active, inputMessage);
        } catch (RuntimeException e) {
            log.error("[worker] 解析输入附件失败：runId={}，error={}",
                    active.runId, e.getClass().getSimpleName());
            finalizeFailure(active, "ATTACHMENT_UNAVAILABLE", "读取任务附件失败");
            return;
        }
        AgentCommand command = new AgentCommand(
                active.runId,
                active.sessionId,
                active.userId,
                inputMessage.content(),
                active.traceId,
                attachments,
                RunInputMetadataCodec.decodeConfirmations(inputMessage.metadataJson()),
                RunInputMetadataCodec.decodeRequestTools(inputMessage.metadataJson()),
                RunInputMetadataCodec.decodeExternalExecutions(inputMessage.metadataJson()));

        publishStarted(active);

        AtomicReference<Throwable> pipelineError = new AtomicReference<>();
        Sinks.Many<RunEvent> runtimeEvents = Sinks.many().unicast().onBackpressureBuffer();
        Disposable pipelineSubscription = eventPublisher
                .publish(runtimeEvents.asFlux())
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(
                        record -> {
                            // 事件已写入日志，执行状态在终态统一落库。
                        },
                        error -> {
                            pipelineError.set(error);
                            active.done.countDown();
                        },
                        active.done::countDown);
        active.pipelineSubscription = pipelineSubscription;

        try {
            Disposable runtimeSubscription = agentRuntime.stream(command)
                    .subscribeOn(Schedulers.boundedElastic())
                    .subscribe(
                            event -> handleRuntimeEvent(active, runtimeEvents, event),
                            error -> handleRuntimeFailure(active, runtimeEvents, pipelineError, error),
                            () -> completeRuntimeStream(active, runtimeEvents));
            active.runtimeSubscription = runtimeSubscription;
        } catch (RuntimeException e) {
            log.error("[worker] 启动 Agent 执行流失败：runId={}，error={}",
                    active.runId, e.getClass().getSimpleName());
            handleRuntimeFailure(active, runtimeEvents, pipelineError, e);
        }

        Outcome outcome = awaitOutcome(active);
        if (outcome == null || active.abandoned) {
            return;
        }
        if (pipelineError.get() != null && outcome.type == OutcomeType.SUCCESS) {
            outcome = Outcome.failed("EVENT_PIPELINE_ERROR", "事件发布链路异常");
        }
        switch (outcome.type) {
            case SUCCESS -> finalizeSuccess(active);
            case CANCELLED -> {
                signalCancel(active, true);
                finalizeCancelled(active, "用户取消");
            }
            case TIMEOUT -> {
                signalCancel(active, true);
                finalizeFailure(active, "RUN_TIMEOUT", "任务执行超时");
            }
            case LEASE_LOST -> {
                signalCancel(active, false);
                log.warn("[worker] 租约失效或 run 状态已变化，终止本地执行且不写终态：runId={}，attempt={}",
                        active.runId, active.attempt);
            }
            case FAILED -> {
                signalCancel(active, false);
                finalizeFailure(active, outcome.code, outcome.message);
            }
            default -> {
                // 不会到达
            }
        }
    }

    private void handleRuntimeEvent(
            ActiveExecution active, Sinks.Many<RunEvent> runtimeEvents, AgentRuntimeEvent event) {
        RunEvent mapped = mapRuntimeEvent(active, event);
        if (mapped != null) {
            runtimeEvents.tryEmitNext(mapped);
        }
    }

    private void handleRuntimeFailure(
            ActiveExecution active,
            Sinks.Many<RunEvent> runtimeEvents,
            AtomicReference<Throwable> pipelineError,
            Throwable error) {
        pipelineError.compareAndSet(null, error);
        if (active.runtimeErrorCode == null) {
            active.runtimeErrorCode = "RUNTIME_ERROR";
            active.runtimeErrorMessage = "Agent 执行失败";
        }
        Sinks.EmitResult result = runtimeEvents.tryEmitComplete();
        if (result.isFailure()) {
            active.done.countDown();
        }
    }

    private void completeRuntimeStream(ActiveExecution active, Sinks.Many<RunEvent> runtimeEvents) {
        Sinks.EmitResult result = runtimeEvents.tryEmitComplete();
        if (result.isFailure()) {
            active.done.countDown();
        }
    }

    private Outcome awaitOutcome(ActiveExecution active) {
        long startedAtMillis = clock.millis();
        long lastRenew = startedAtMillis;
        long lastCancelCheck = 0L;
        long renewIntervalMs = Math.max(1L, properties.getLeaseRenewInterval().toMillis());
        Duration timeout = properties.getRunTimeout();
        long timeoutMs = timeout == null ? 0L : Math.max(1L, timeout.toMillis());
        while (true) {
            boolean finished;
            try {
                finished = active.done.await(POLL_SLICE_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Outcome.failed("WORKER_INTERRUPTED", "任务执行被中断");
            }
            if (finished) {
                disposeRuntime(active);
                if (active.runtimeErrorCode != null && !active.runtimeErrorCode.isBlank()) {
                    if ("CANCELLED".equalsIgnoreCase(active.runtimeErrorCode)) {
                        return Outcome.CANCELLED;
                    }
                    return Outcome.failed(active.runtimeErrorCode, active.runtimeErrorMessage);
                }
                return Outcome.SUCCESS;
            }
            long now = clock.millis();
            if (timeoutMs > 0L && now - startedAtMillis >= timeoutMs) {
                return Outcome.TIMEOUT;
            }
            if (now - lastRenew >= renewIntervalMs) {
                boolean renewed;
                try {
                    renewed = leaseManager.renew(active.runId, workerId, active.attempt, now);
                } catch (RuntimeException e) {
                    log.warn("[worker] 续租异常：runId={}，error={}",
                            active.runId, e.getClass().getSimpleName());
                    renewed = false;
                }
                if (!renewed) {
                    return Outcome.LEASE_LOST;
                }
                lastRenew = now;
            }
            if (lastCancelCheck == 0L || now - lastCancelCheck >= CANCEL_POLL_INTERVAL_MS) {
                lastCancelCheck = now;
                AgentRunRecord latest;
                try {
                    latest = runStore.findById(active.runId).orElse(null);
                } catch (RuntimeException e) {
                    log.warn("[worker] 轮询数据库取消标记失败：runId={}，error={}",
                            active.runId, e.getClass().getSimpleName());
                    continue;
                }
                if (latest == null
                        || latest.status() != RunStatus.RUNNING
                        || !workerId.equals(latest.leaseOwner())
                        || latest.attempt() != active.attempt) {
                    return Outcome.LEASE_LOST;
                }
                if (latest.cancelRequested()) {
                    return Outcome.CANCELLED;
                }
            }
        }
    }

    /** 把运行时事件映射为稳定事件；正文增量同步累计到输出缓冲区。 */
    private RunEvent mapRuntimeEvent(ActiveExecution active, AgentRuntimeEvent event) {
        if (event == null || event instanceof AgentRuntimeEvent.Start) {
            return null;
        }
        if (event instanceof AgentRuntimeEvent.Thinking thinking) {
            String delta = thinking.delta();
            return delta == null || delta.isEmpty() ? null : RunEvent.thinking(active.runId, delta);
        }
        if (event instanceof AgentRuntimeEvent.ThinkingEnd) {
            return null;
        }
        if (event instanceof AgentRuntimeEvent.Content content) {
            String delta = content.delta();
            if (delta == null || delta.isEmpty()) {
                return null;
            }
            synchronized (active.outputLock) {
                active.output.append(delta);
            }
            return RunEvent.content(active.runId, delta);
        }
        if (event instanceof AgentRuntimeEvent.ToolStart toolStart) {
            return RunEvent.toolStart(active.runId, toolStart.toolCallId(), toolStart.name());
        }
        if (event instanceof AgentRuntimeEvent.ToolEnd toolEnd) {
            return RunEvent.toolEnd(
                    active.runId,
                    toolEnd.toolCallId(),
                    toolEnd.name(),
                    toolEnd.state(),
                    toolEnd.durationMs());
        }
        if (event instanceof AgentRuntimeEvent.Prompt prompt) {
            return RunEvent.prompt(active.runId, prompt.source(), prompt.text());
        }
        if (event instanceof AgentRuntimeEvent.Context context) {
            List<RunContextItem> items = context.items().stream()
                    .map(item -> new RunContextItem(item.role(), item.text(), item.latest()))
                    .toList();
            return RunEvent.context(
                    active.runId, context.callIndex(), items, context.toolNames());
        }
        if (event instanceof AgentRuntimeEvent.ToolArgs toolArgs) {
            return RunEvent.toolArgs(
                    active.runId, toolArgs.toolCallId(), toolArgs.name(), toolArgs.delta());
        }
        if (event instanceof AgentRuntimeEvent.ToolResult toolResult) {
            return RunEvent.toolResult(
                    active.runId, toolResult.toolCallId(), toolResult.name(), toolResult.delta());
        }
        if (event instanceof AgentRuntimeEvent.Usage usage) {
            return RunEvent.usage(active.runId, usageJson(usage));
        }
        if (event instanceof AgentRuntimeEvent.ConfirmRequired confirmRequired) {
            // 工具调用等待人工确认：本次 run 正常结束，卡片由前端渲染，下一次调用必须携带确认决定。
            List<RunPendingToolCall> pending = confirmRequired.pending().stream()
                    .map(item -> new RunPendingToolCall(item.toolCallId(), item.name(), item.inputJson()))
                    .toList();
            log.info("[confirm] 工具调用等待人工确认：runId={}，sessionId={}，pending={}",
                    active.runId, active.sessionId, pending.size());
            return RunEvent.confirmRequired(active.runId, pending);
        }
        if (event instanceof AgentRuntimeEvent.ExternalExecutionRequired externalRequired) {
            // 外部执行工具挂起：本次 run 结束，等待调用方提交执行结果后恢复。
            List<RunPendingToolCall> pending = externalRequired.pending().stream()
                    .map(item -> new RunPendingToolCall(item.toolCallId(), item.name(), item.inputJson()))
                    .toList();
            log.info("[external] 工具调用等待外部执行：runId={}，sessionId={}，pending={}",
                    active.runId, active.sessionId, pending.size());
            return RunEvent.externalExecutionRequired(active.runId, pending);
        }
        if (event instanceof AgentRuntimeEvent.End end) {
            if (end.content() != null && !end.content().isEmpty()) {
                synchronized (active.outputLock) {
                    String current = active.output.toString();
                    if (current.isEmpty()) {
                        active.output.append(end.content());
                    } else if (end.content().length() > current.length()
                            && end.content().startsWith(current)) {
                        active.output.setLength(0);
                        active.output.append(end.content());
                    }
                }
            }
            return null;
        }
        if (event instanceof AgentRuntimeEvent.Error error) {
            active.runtimeErrorCode = error.code();
            active.runtimeErrorMessage = error.message();
            return null;
        }
        return null;
    }

    /** 拼装 token 用量 JSON：字段全部为数值，无需引入序列化器。 */
    private static String usageJson(AgentRuntimeEvent.Usage usage) {
        return "{\"callIndex\":" + usage.callIndex()
                + ",\"inputTokens\":" + usage.inputTokens()
                + ",\"outputTokens\":" + usage.outputTokens()
                + ",\"cachedTokens\":" + usage.cachedTokens()
                + ",\"cacheCreationTokens\":" + usage.cacheCreationTokens()
                + ",\"reasoningTokens\":" + usage.reasoningTokens()
                + ",\"toolUsePromptTokens\":" + usage.toolUsePromptTokens()
                + ",\"totalTokens\":" + usage.totalTokens()
                + ",\"cumulativeInputTokens\":" + usage.cumulativeInputTokens()
                + ",\"cumulativeOutputTokens\":" + usage.cumulativeOutputTokens()
                + ",\"cumulativeTotalTokens\":" + usage.cumulativeTotalTokens()
                + "}";
    }

    private void finalizeSuccess(ActiveExecution active) {
        String content = active.outputSnapshot();
        long now = clock.millis();
        String outputMessageId = null;
        boolean saveFailed = false;
        boolean completed = false;
        RunEvent convergedCancel = null;
        // 与下线中止互斥：避免“已保存输出消息但终态 CAS 被 releaseLease 抢先”产生孤立助手消息。
        synchronized (active.finalizeLock) {
            if (active.abandoned) {
                return;
            }
            if (!content.isBlank()) {
                outputMessageId = UUID.randomUUID().toString();
                try {
                    messageStore.save(new ConversationMessage(
                            outputMessageId,
                            active.sessionId,
                            active.runId,
                            active.userId,
                            "ASSISTANT",
                            content,
                            "text",
                            null,
                            now));
                } catch (RuntimeException e) {
                    log.error("[worker] 保存输出消息失败：runId={}，error={}",
                            active.runId, e.getClass().getSimpleName());
                    saveFailed = true;
                }
            }
            if (!saveFailed) {
                try {
                    completed = runStore.complete(
                            active.runId, workerId, active.attempt, outputMessageId, null, now);
                } catch (RuntimeException e) {
                    log.error("[worker] 落 COMPLETED 终态失败：runId={}，error={}",
                            active.runId, e.getClass().getSimpleName());
                    completed = false;
                }
                if (!completed) {
                    convergedCancel = tryConvergeConcurrentCancelLocked(
                            active, outputMessageId, "用户取消", now);
                }
            }
        }
        if (saveFailed) {
            finalizeFailure(active, "MESSAGE_SAVE_FAILED", "保存输出消息失败");
            return;
        }
        if (!completed) {
            if (convergedCancel != null) {
                publishConvergedCancel(active, convergedCancel, now);
            }
            return;
        }
        metrics.runCompleted();
        recordExecutionDuration(active, now, "COMPLETED");
        publishTerminal(RunEvent.completed(
                active.runId, RunStatus.COMPLETED.name(), null, outputMessageId));
        log.info("[worker] run 执行完成：runId={}，sessionId={}，attempt={}，durationMs={}，outputChars={}",
                active.runId, active.sessionId, active.attempt,
                Math.max(0L, now - active.startedAtMillis), content.length());
    }

    private void finalizeFailure(ActiveExecution active, String rawCode, String rawMessage) {
        String code = rawCode == null || rawCode.isBlank() ? "RUNTIME_ERROR" : rawCode;
        String message = rawMessage == null || rawMessage.isBlank() ? "任务执行失败" : rawMessage;
        String content = active.outputSnapshot();
        long now = clock.millis();
        boolean failed = false;
        RunEvent convergedCancel = null;
        synchronized (active.finalizeLock) {
            if (active.abandoned) {
                return;
            }
            String outputMessageId = savePartialMessageQuietly(active, content, now);
            try {
                failed = runStore.fail(
                        active.runId, workerId, active.attempt,
                        code, message, outputMessageId, null, now);
            } catch (RuntimeException e) {
                log.error("[worker] 落 FAILED 终态失败：runId={}，error={}",
                        active.runId, e.getClass().getSimpleName());
                failed = false;
            }
            if (!failed) {
                convergedCancel = tryConvergeConcurrentCancelLocked(
                        active, outputMessageId, "用户取消", now);
            }
        }
        if (!failed) {
            if (convergedCancel != null) {
                publishConvergedCancel(active, convergedCancel, now);
            }
            return;
        }
        metrics.runFailed();
        recordExecutionDuration(active, now, "FAILED");
        publishTerminal(RunEvent.failed(active.runId, code, message));
        log.warn("[worker] run 执行失败：runId={}，sessionId={}，attempt={}，code={}，durationMs={}",
                active.runId, active.sessionId, active.attempt, code,
                Math.max(0L, now - active.startedAtMillis));
    }

    private void finalizeCancelled(ActiveExecution active, String reason) {
        String safeReason = reason == null || reason.isBlank() ? "用户取消" : reason;
        String content = active.outputSnapshot();
        long now = clock.millis();
        boolean cancelled = false;
        synchronized (active.finalizeLock) {
            if (active.abandoned) {
                return;
            }
            String outputMessageId = savePartialMessageQuietly(active, content, now);
            try {
                cancelled = runStore.cancelRunning(
                        active.runId, workerId, active.attempt, outputMessageId, null, now);
            } catch (RuntimeException e) {
                log.error("[worker] 落 CANCELLED 终态失败：runId={}，error={}",
                        active.runId, e.getClass().getSimpleName());
                cancelled = false;
            }
        }
        if (!cancelled) {
            log.info("[worker] 取消终态 CAS 未命中（已被其他流程收敛）：runId={}，attempt={}",
                    active.runId, active.attempt);
            return;
        }
        metrics.runCancelled();
        recordExecutionDuration(active, now, "CANCELLED");
        publishTerminal(RunEvent.cancelled(active.runId, safeReason));
        log.info("[worker] run 已取消：runId={}，sessionId={}，attempt={}，reason={}，partialChars={}",
                active.runId, active.sessionId, active.attempt, safeReason, content.length());
    }

    /**
     * 终态 CAS 未命中时重新判断：若因并发取消请求导致，则按取消收敛并复用已保存的输出消息，
     * 避免同一 run 保存重复助手消息；其余情况视为被新 Worker/Reaper 接管，放弃写终态与事件。
     *
     * <p>调用方必须持有 {@link ActiveExecution#finalizeLock}，且发布事件在锁外执行。
     */
    private RunEvent tryConvergeConcurrentCancelLocked(
            ActiveExecution active, String outputMessageId, String cancelReason, long now) {
        AgentRunRecord latest;
        try {
            latest = runStore.findById(active.runId).orElse(null);
        } catch (RuntimeException e) {
            log.warn("[worker] 终态 CAS 失败后查询 run 失败：runId={}", active.runId);
            return null;
        }
        if (latest == null
                || latest.status() != RunStatus.RUNNING
                || !workerId.equals(latest.leaseOwner())
                || latest.attempt() != active.attempt
                || !latest.cancelRequested()) {
            log.info("[worker] 终态 CAS 未命中且已失去租约/无需取消收敛：runId={}，attempt={}",
                    active.runId, active.attempt);
            return null;
        }
        boolean cancelled;
        try {
            cancelled = runStore.cancelRunning(
                    active.runId, workerId, active.attempt, outputMessageId, null, now);
        } catch (RuntimeException e) {
            log.error("[worker] 并发取消收敛失败：runId={}，error={}",
                    active.runId, e.getClass().getSimpleName());
            return null;
        }
        return cancelled ? RunEvent.cancelled(active.runId, cancelReason) : null;
    }

    private void publishConvergedCancel(ActiveExecution active, RunEvent event, long now) {
        metrics.runCancelled();
        recordExecutionDuration(active, now, "CANCELLED");
        publishTerminal(event);
        log.info("[worker] 并发取消已收敛：runId={}，attempt={}", active.runId, active.attempt);
    }

    private String savePartialMessageQuietly(ActiveExecution active, String content, long now) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String messageId = UUID.randomUUID().toString();
        try {
            messageStore.save(new ConversationMessage(
                    messageId,
                    active.sessionId,
                    active.runId,
                    active.userId,
                    "ASSISTANT",
                    content,
                    "text",
                    null,
                    now));
            return messageId;
        } catch (RuntimeException e) {
            log.warn("[worker] 保存部分输出失败（忽略并继续落终态）：runId={}，error={}",
                    active.runId, e.getClass().getSimpleName());
            return null;
        }
    }

    private void publishStarted(ActiveExecution active) {
        RunEvent started = RunEvent.started(active.runId, active.sessionId, active.traceId);
        if (!appendEventWithRetry(started)) {
            log.warn("[worker] run_started 事件写入失败：runId={}", active.runId);
        }
    }

    private void publishTerminal(RunEvent event) {
        if (!appendEventWithRetry(event)) {
            log.warn("[worker] 终态事件写入失败，将由 SSE 数据库兜底补齐：runId={}，type={}",
                    event.runId(), event.type());
        }
    }

    private boolean appendEventWithRetry(RunEvent event) {
        for (int attempt = 1; attempt <= EVENT_APPEND_ATTEMPTS; attempt++) {
            try {
                eventLog.append(event);
                return true;
            } catch (RuntimeException e) {
                metrics.kafkaProduceFailed();
                if (attempt == EVENT_APPEND_ATTEMPTS) {
                    log.warn("[worker] 事件写入重试耗尽：runId={}，type={}，error={}",
                            event.runId(), event.type(), e.getClass().getSimpleName());
                    return false;
                }
                log.warn("[worker] 事件写入失败，准备重试：runId={}，type={}，attempt={}，error={}",
                        event.runId(), event.type(), attempt, e.getClass().getSimpleName());
            }
        }
        return false;
    }

    private void recordExecutionDuration(ActiveExecution active, long now, String status) {
        metrics.recordExecutionDuration(
                status, Duration.ofMillis(Math.max(0L, now - active.startedAtMillis)));
    }

    /** 发送取消信号并释放本地订阅：先等待运行时短暂自然收敛，超时后强制 dispose。 */
    private void signalCancel(ActiveExecution active, boolean waitGrace) {
        try {
            agentRuntime.cancel(active.runId);
        } catch (RuntimeException e) {
            log.warn("[worker] 调用运行时取消失败：runId={}，error={}",
                    active.runId, e.getClass().getSimpleName());
        }
        if (waitGrace && active.done.getCount() > 0) {
            try {
                active.done.await(CANCEL_GRACE_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        disposeRuntime(active);
        Disposable pipeline = active.pipelineSubscription;
        if (pipeline != null && !pipeline.isDisposed()) {
            pipeline.dispose();
        }
    }

    private void disposeRuntime(ActiveExecution active) {
        Disposable current = active.runtimeSubscription;
        if (current != null && !current.isDisposed()) {
            current.dispose();
        }
    }

    private void markReleasedForRedelivery(ActiveExecution active) {
        try {
            runStore.releaseLease(active.runId, workerId, active.attempt, clock.millis());
        } catch (RuntimeException e) {
            log.warn("[worker] 释放租约失败：runId={}，error={}",
                    active.runId, e.getClass().getSimpleName());
        }
    }

    /** 停止接受新命令（已提交执行的 run 不受影响）。 */
    public void beginShutdown() {
        accepting.set(false);
    }

    /** 恢复接受新命令（优雅下线取消或重新启动时）。 */
    public void resumeAccepting() {
        accepting.set(true);
    }

    /** 当前本地执行中的 run 数量。 */
    public int activeCount() {
        return activeExecutions.size();
    }

    /**
     * 等待所有本地执行中的 run 结束，最长等待指定宽限时间。
     *
     * @param timeout 最长等待时间
     * @return 全部结束返回 {@code true}，超时返回 {@code false}
     */
    public boolean awaitIdle(Duration timeout) {
        long safeNanos = timeout == null || timeout.isNegative() ? 0L : timeout.toNanos();
        long deadline = System.nanoTime() + safeNanos;
        synchronized (idleMonitor) {
            while (!activeExecutions.isEmpty()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    return false;
                }
                long millis = remaining / 1_000_000L;
                int nanos = (int) (remaining % 1_000_000L);
                try {
                    idleMonitor.wait(millis, nanos);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * 优雅下线宽限期结束仍有未完成 run 时强制中止：取消本地执行、释放租约回 {@code QUEUED}，
     * 不写终态也不写终态事件，由 Kafka rebalance 与 Reaper 重新投递。
     */
    public void abortInFlightForShutdown() {
        long now = clock.millis();
        for (ActiveExecution active : activeExecutions.values()) {
            boolean released;
            synchronized (active.finalizeLock) {
                active.abandoned = true;
                try {
                    released = runStore.releaseLease(
                            active.runId, workerId, active.attempt, now);
                } catch (RuntimeException e) {
                    log.error("[worker] 下线释放租约失败：runId={}，error={}",
                            active.runId, e.getClass().getSimpleName());
                    released = false;
                }
            }
            signalCancel(active, false);
            active.done.countDown();
            log.warn("[worker] 下线宽限期已到，中止未完成 run 并释放租约：runId={}，attempt={}，released={}",
                    active.runId, active.attempt, released);
        }
    }

    /** 关闭执行线程池（在停机流程末尾调用）。 */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(1, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    private enum OutcomeType {
        SUCCESS,
        CANCELLED,
        TIMEOUT,
        LEASE_LOST,
        FAILED
    }

    /** 执行等待循环的结局。 */
    private static final class Outcome {
        private static final Outcome SUCCESS = new Outcome(OutcomeType.SUCCESS, null, null);
        private static final Outcome CANCELLED = new Outcome(OutcomeType.CANCELLED, null, null);
        private static final Outcome TIMEOUT = new Outcome(OutcomeType.TIMEOUT, null, null);
        private static final Outcome LEASE_LOST = new Outcome(OutcomeType.LEASE_LOST, null, null);

        private final OutcomeType type;
        private final String code;
        private final String message;

        private Outcome(OutcomeType type, String code, String message) {
            this.type = type;
            this.code = code;
            this.message = message;
        }

        private static Outcome failed(String code, String message) {
            return new Outcome(OutcomeType.FAILED, code, message);
        }
    }

    /** 单次 run 执行上下文与累计状态。 */
    private static final class ActiveExecution {
        private final String runId;
        private final String sessionId;
        private final String userId;
        private final String traceId;
        private final String inputMessageId;
        private final int attempt;
        private final long startedAtMillis;
        private final Object outputLock = new Object();
        private final Object finalizeLock = new Object();
        private final StringBuilder output = new StringBuilder();
        private final CountDownLatch done = new CountDownLatch(1);
        private volatile Disposable runtimeSubscription;
        private volatile Disposable pipelineSubscription;
        private volatile boolean abandoned;
        private volatile String runtimeErrorCode;
        private volatile String runtimeErrorMessage;

        private ActiveExecution(AgentRunRecord run, String traceId, long startedAtMillis) {
            this.runId = run.runId();
            this.sessionId = run.sessionId();
            this.userId = run.userId();
            this.traceId = traceId != null ? traceId : (run.traceId() == null ? "" : run.traceId());
            this.inputMessageId = run.inputMessageId();
            this.attempt = run.attempt();
            this.startedAtMillis = startedAtMillis;
        }

        private String outputSnapshot() {
            synchronized (outputLock) {
                return output.toString();
            }
        }
    }
}
