package org.example.scaffold.chat.run;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.attachment.AttachmentRef;
import org.example.scaffold.attachment.AttachmentService;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventLog;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.chat.queue.RunQueue;
import org.example.scaffold.chat.queue.RunQueueUnavailableException;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.common.ratelimit.InMemoryRateLimiter;
import org.example.scaffold.common.ratelimit.RateLimiter;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.controller.chat.dto.PendingExternalExecutionsResponse;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.persistence.message.ConversationMessage;
import org.example.scaffold.persistence.message.ConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.runtime.PendingConfirmationService;
import org.example.scaffold.runtime.PendingExternalExecutionService;
import org.example.scaffold.runtime.contract.AgentConfirmation;
import org.example.scaffold.runtime.contract.AgentExternalExecutionResult;
import org.example.scaffold.runtime.contract.AgentPendingToolCall;
import org.example.scaffold.runtime.contract.AgentRequestTool;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 长任务 run 业务服务：创建（幂等 / 单会话单活跃 / 限流 / 入队失败收敛）、查询、取消与历史消息分页。
 *
 * <p>约定：
 * <ul>
 *   <li>数据库是 run 状态事实源：创建时在单个事务内写入 {@code agent_run} 与用户输入消息，
 *       提交后再同步 produce 命令到任务队列；produce 失败将 run CAS 为 {@code FAILED / ENQUEUE_FAILED} 并返回 503；</li>
 *   <li>幂等键按 {@code (userId, idempotencyKey)} 唯一：请求一致返回已有 run，不一致返回 {@code 409 IDEMPOTENCY_CONFLICT}；</li>
 *   <li>同一会话仅允许一个活跃 run（{@code QUEUED/RUNNING} 由 DB 唯一约束兜底），冲突返回
 *       {@code 409 RUN_ALREADY_ACTIVE} 并携带 {@code details.activeRunId}；</li>
 *   <li>取消幂等：{@code QUEUED} 直接 CAS 到 {@code CANCELLED} 并写终态事件（已终态返回 200）；
 *       {@code RUNNING} 仅写 {@code cancel_requested=1}，由 Worker 在 ≤1s 内检出并收敛（返回 202）；</li>
 *   <li>所有查询、取消、历史消息接口都校验归属：不属于当前用户统一按不存在（404）处理，避免资源枚举；</li>
 *   <li>创建频率与单用户活跃 run 上限使用进程内滑动窗口/数据库计数，超限返回 429；日志不输出用户输入正文。</li>
 * </ul>
 */
@Slf4j
public class ChatRunService {

    /** 创建频率限制窗口。 */
    private static final long RATE_LIMIT_WINDOW_MS = 60_000L;

    /** 会话/用户标识长度上限（与 schema VARCHAR(191) 对齐）。 */
    private static final int MAX_KEY_LENGTH = 191;

    /** 幂等键长度上限（与 schema VARCHAR(128) 对齐）。 */
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    /** 单次确认请求允许的最大工具调用数量。 */
    private static final int MAX_CONFIRMATIONS = 20;

    /** 单次请求允许的最大请求级工具数量。 */
    private static final int MAX_REQUEST_TOOLS = 20;

    /** 单次请求允许的最大外部执行结果数量。 */
    private static final int MAX_EXTERNAL_EXECUTIONS = 20;

    /** 外部执行结果输出最大字符数。 */
    private static final int MAX_EXTERNAL_OUTPUT_CHARS = 20000;

    /** 外部执行结果回填时写入的输入占位文案。 */
    private static final String EXTERNAL_RESULT_TEXT = "已提交外部工具执行结果";

    /** 拒绝原因长度上限。 */
    private static final int MAX_CONFIRMATION_REASON_LENGTH = 200;

    /** 允许执行待确认工具调用时写入的输入占位文案。 */
    private static final String CONFIRM_ALLOW_TEXT = "已允许执行待确认的工具调用";

    /** 拒绝执行待确认工具调用时写入的输入占位文案。 */
    private static final String CONFIRM_DENY_TEXT = "已拒绝待确认的工具调用";

    /** 入队失败时的稳定错误码。 */
    private static final String ENQUEUE_FAILED = "ENQUEUE_FAILED";

    /** 工具入参序列化器（仅用于待外部执行查询响应）。 */
    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private final AgentRunStore runStore;
    private final ConversationMessageStore messageStore;
    private final RunQueue queue;
    private final RunEventLog eventLog;
    private final RunProperties properties;
    private final RunMetrics metrics;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    /** 附件服务（可选）：为空表示未装配附件能力，带附件的创建请求会被拒绝。 */
    private final AttachmentService attachmentService;
    /** 待确认工具调用查询（可选）：为空表示不提供待确认查询接口。 */
    private final PendingConfirmationService pendingConfirmationService;
    /** 待外部执行查询（可选）：为空表示不提供待外部执行查询接口。 */
    private final PendingExternalExecutionService pendingExternalExecutionService;
    /** 创建限流器：默认使用进程内实现，多节点部署可注入 Redis 实现。 */
    private final RateLimiter rateLimiter;

    /**
     * 创建 run 服务（系统时钟）。
     *
     * @param runStore        run 存储
     * @param messageStore    会话消息存储
     * @param queue           任务命令队列
     * @param eventLog        事件日志
     * @param properties      run 配置
     * @param metrics         指标门面，可为空
     * @param transactionManager 事务管理器
     */
    public ChatRunService(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics metrics,
            PlatformTransactionManager transactionManager) {
        this(runStore, messageStore, queue, eventLog, properties, metrics,
                transactionManager, Clock.systemUTC(), null);
    }

    /**
     * 创建 run 服务（可注入时钟，便于测试）。
     *
     * @param runStore        run 存储
     * @param messageStore    会话消息存储
     * @param queue           任务命令队列
     * @param eventLog        事件日志
     * @param properties      run 配置
     * @param metrics         指标门面，可为空
     * @param transactionManager 事务管理器
     * @param clock           时钟
     */
    public ChatRunService(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics metrics,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this(runStore, messageStore, queue, eventLog, properties, metrics,
                transactionManager, clock, null);
    }

    /**
     * 创建 run 服务（可注入时钟与附件服务）。
     *
     * @param runStore           run 存储
     * @param messageStore       会话消息存储
     * @param queue              任务命令队列
     * @param eventLog           事件日志
     * @param properties         run 配置
     * @param metrics            指标门面，可为空
     * @param transactionManager 事务管理器
     * @param clock              时钟
     * @param attachmentService  附件服务，可为空（为空时不支持带附件创建）
     */
    public ChatRunService(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics metrics,
            PlatformTransactionManager transactionManager,
            Clock clock,
            AttachmentService attachmentService) {
        this(runStore, messageStore, queue, eventLog, properties, metrics,
                transactionManager, clock, attachmentService, null);
    }

    /**
     * 创建 run 服务（可注入时钟、附件服务与待确认查询服务）。
     *
     * @param runStore                   run 存储
     * @param messageStore               会话消息存储
     * @param queue                      任务命令队列
     * @param eventLog                   事件日志
     * @param properties                 run 配置
     * @param metrics                    指标门面，可为空
     * @param transactionManager         事务管理器
     * @param clock                      时钟
     * @param attachmentService          附件服务，可为空（为空时不支持带附件创建）
     * @param pendingConfirmationService 待确认工具调用查询，可为空（为空时不提供待确认查询）
     */
    public ChatRunService(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics metrics,
            PlatformTransactionManager transactionManager,
            Clock clock,
            AttachmentService attachmentService,
            PendingConfirmationService pendingConfirmationService) {
        this(
                runStore,
                messageStore,
                queue,
                eventLog,
                properties,
                metrics,
                transactionManager,
                clock,
                attachmentService,
                pendingConfirmationService,
                null);
    }

    /**
     * 创建 run 服务（可注入限流器，支持 Redis 多节点限流）。
     *
     * @param runStore                   run 存储
     * @param messageStore               会话消息存储
     * @param queue                      任务命令队列
     * @param eventLog                   事件日志
     * @param properties                 run 配置
     * @param metrics                    指标门面，可为空
     * @param transactionManager         事务管理器
     * @param clock                      时钟
     * @param attachmentService          附件服务，可为空（为空时不支持带附件创建）
     * @param pendingConfirmationService 待确认工具调用查询，可为空（为空时不提供待确认查询）
     * @param rateLimiter                限流器，可为空（默认使用进程内滑动窗口实现）
     */
    public ChatRunService(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics metrics,
            PlatformTransactionManager transactionManager,
            Clock clock,
            AttachmentService attachmentService,
            PendingConfirmationService pendingConfirmationService,
            RateLimiter rateLimiter) {
        this(runStore, messageStore, queue, eventLog, properties, metrics, transactionManager,
                clock, attachmentService, pendingConfirmationService, rateLimiter, null);
    }

    /**
     * 创建 run 服务（可注入限流器与待外部执行查询）。
     *
     * @param runStore                        run 存储
     * @param messageStore                    会话消息存储
     * @param queue                           任务命令队列
     * @param eventLog                        事件日志
     * @param properties                      run 配置
     * @param metrics                         指标门面，可为空
     * @param transactionManager              事务管理器
     * @param clock                           时钟
     * @param attachmentService               附件服务，可为空
     * @param pendingConfirmationService      待确认工具调用查询，可为空
     * @param rateLimiter                     限流器，可为空
     * @param pendingExternalExecutionService 待外部执行查询，可为空
     */
    public ChatRunService(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics metrics,
            PlatformTransactionManager transactionManager,
            Clock clock,
            AttachmentService attachmentService,
            PendingConfirmationService pendingConfirmationService,
            RateLimiter rateLimiter,
            PendingExternalExecutionService pendingExternalExecutionService) {
        if (runStore == null
                || messageStore == null
                || queue == null
                || eventLog == null
                || properties == null
                || transactionManager == null
                || clock == null) {
            throw new IllegalArgumentException("ChatRunService 依赖不能为空");
        }
        this.runStore = runStore;
        this.messageStore = messageStore;
        this.queue = queue;
        this.eventLog = eventLog;
        this.properties = properties;
        this.metrics = metrics == null ? new RunMetrics() : metrics;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.attachmentService = attachmentService;
        this.pendingConfirmationService = pendingConfirmationService;
        this.pendingExternalExecutionService = pendingExternalExecutionService;
        this.rateLimiter = rateLimiter == null ? new InMemoryRateLimiter() : rateLimiter;
    }

    /**
     * 创建（或幂等返回）一个长任务 run。
     *
     * @param userId         当前用户标识
     * @param sessionId      会话标识
     * @param input          用户输入文本
     * @param idempotencyKey 幂等键，可为空（为空时服务端生成）
     * @param traceId        链路追踪标识，可为空
     * @return 创建结果（含是否新建，用于 202/200）
     * @throws ApiException 参数非法（400）、幂等冲突（409）、会话已有活跃 run（409）、限流（429）、入队失败（503）
     */
    public CreateOutcome createRun(
            String userId,
            String sessionId,
            String input,
            String idempotencyKey,
            String traceId) {
        return createRun(userId, sessionId, input, idempotencyKey, traceId, List.of());
    }

    /**
     * 创建（或幂等返回）一个长任务 run，可携带附件。
     *
     * @param userId         当前用户标识
     * @param sessionId      会话标识
     * @param input          用户输入文本；携带附件时允许为空
     * @param idempotencyKey 幂等键，可为空（为空时服务端生成）
     * @param traceId        链路追踪标识，可为空
     * @param attachmentIds  附件标识列表，可为空
     * @return 创建结果（含是否新建，用于 202/200）
     * @throws ApiException 参数非法（400）、幂等冲突（409）、会话已有活跃 run（409）、限流（429）、入队失败（503）
     */
    public CreateOutcome createRun(
            String userId,
            String sessionId,
            String input,
            String idempotencyKey,
            String traceId,
            List<String> attachmentIds) {
        return createRun(userId, sessionId, input, idempotencyKey, traceId, attachmentIds, List.of());
    }

    /**
     * 创建（或幂等返回）一个长任务 run，可携带附件与人工确认决定（HITL 恢复）。
     *
     * <p>携带确认决定时输入允许为空：服务端按「全部允许 / 存在拒绝」写入说明文案，
     * 真正的工具调用由运行时按会话状态还原，前端无法伪造工具入参。
     *
     * @param userId         当前用户标识
     * @param sessionId      会话标识
     * @param input          用户输入文本；携带附件或确认决定时允许为空
     * @param idempotencyKey 幂等键，可为空（为空时服务端生成）
     * @param traceId        链路追踪标识，可为空
     * @param attachmentIds  附件标识列表，可为空
     * @param confirmations  人工确认决定列表，可为空
     * @return 创建结果（含是否新建，用于 202/200）
     * @throws ApiException 参数非法（400）、幂等冲突（409）、会话已有活跃 run（409）、限流（429）、入队失败（503）
     */
    public CreateOutcome createRun(
            String userId,
            String sessionId,
            String input,
            String idempotencyKey,
            String traceId,
            List<String> attachmentIds,
            List<AgentConfirmation> confirmations) {
        return createRun(userId, sessionId, input, idempotencyKey, traceId,
                attachmentIds, confirmations, List.of(), List.of());
    }

    /**
     * 创建（或幂等返回）一个长任务 run，可携带附件、确认决定、请求级工具与外部执行结果。
     *
     * @param userId             当前用户标识
     * @param sessionId          会话标识
     * @param input              用户输入文本；携带附件/确认决定/外部执行结果时允许为空
     * @param idempotencyKey     幂等键，可为空（为空时服务端生成）
     * @param traceId            链路追踪标识，可为空
     * @param attachmentIds      附件标识列表，可为空
     * @param confirmations      人工确认决定列表，可为空
     * @param requestTools       请求级工具定义列表，可为空
     * @param externalExecutions 外部执行工具结果列表，可为空
     * @return 创建结果（含是否新建，用于 202/200）
     */
    public CreateOutcome createRun(
            String userId,
            String sessionId,
            String input,
            String idempotencyKey,
            String traceId,
            List<String> attachmentIds,
            List<AgentConfirmation> confirmations,
            List<AgentRequestTool> requestTools,
            List<AgentExternalExecutionResult> externalExecutions) {
        String owner = requireKey(userId, "userId");
        String session = requireKey(sessionId, "sessionId");
        // 附件先做归属与数量校验：仅发送附件时允许输入为空，正文用占位文案落库（消息正文不允许空串）。
        List<AttachmentRef> attachments = resolveAttachments(owner, attachmentIds);
        List<AgentConfirmation> decisions = requireConfirmations(confirmations);
        List<AgentRequestTool> tools = requireRequestTools(requestTools);
        List<AgentExternalExecutionResult> externalResults =
                requireExternalExecutions(externalExecutions);
        if (!decisions.isEmpty() && !externalResults.isEmpty()) {
            throw new IllegalArgumentException("确认决定与外部执行结果不能同时提交");
        }
        String effectiveInput = input == null ? "" : input;
        if (effectiveInput.isBlank()) {
            if (!decisions.isEmpty()) {
                effectiveInput = decisions.stream().allMatch(AgentConfirmation::confirmed)
                        ? CONFIRM_ALLOW_TEXT
                        : CONFIRM_DENY_TEXT;
            } else if (!externalResults.isEmpty()) {
                effectiveInput = EXTERNAL_RESULT_TEXT;
            } else if (!attachments.isEmpty()) {
                effectiveInput = AttachmentService.PLACEHOLDER_TEXT;
            } else {
                throw new IllegalArgumentException("输入内容不能为空");
            }
        }
        if (effectiveInput.length() > properties.getMaxInputChars()) {
            throw new IllegalArgumentException(
                    "输入内容超过长度上限 " + properties.getMaxInputChars() + " 字符");
        }
        String metadataJson =
                RunInputMetadataCodec.encode(attachments, decisions, tools, externalResults);
        String key = resolveIdempotencyKey(idempotencyKey);
        String safeTraceId = traceId == null || traceId.isBlank() ? null : traceId.trim();
        if (safeTraceId != null && safeTraceId.length() > 64) {
            safeTraceId = safeTraceId.substring(0, 64);
        }

        // 1. 幂等重放：同一用户同一幂等键且请求一致时直接返回已有 run（不占用限流配额）。
        Optional<AgentRunRecord> existing = runStore.findByIdempotencyKey(owner, key);
        if (existing.isPresent()) {
            return resolveIdempotent(existing.get(), session, effectiveInput, metadataJson);
        }

        // 2. 限流与活跃数校验：原子占用一次配额，幂等重放不占配额。
        long now = clock.millis();
        int rateLimit = Math.max(1, properties.getCreateRateLimitPerMinute());
        if (!rateLimiter.tryAcquire(owner, rateLimit, Duration.ofMillis(RATE_LIMIT_WINDOW_MS), now)) {
            throw new ApiException(
                    ApiErrorCodes.RATE_LIMITED,
                    HttpStatus.TOO_MANY_REQUESTS,
                    "创建任务过于频繁，请稍后重试");
        }
        runStore.findActiveBySession(session).ifPresent(active -> {
            throw new ApiException(
                    ApiErrorCodes.RUN_ALREADY_ACTIVE,
                    HttpStatus.CONFLICT,
                    "当前会话已有运行中的任务",
                    Map.of("activeRunId", active.runId()));
        });
        int maxActive = properties.getMaxActivePerUser();
        List<AgentRunRecord> activeRuns = runStore.findActiveByUser(owner);
        if (activeRuns.size() >= maxActive) {
            throw new ApiException(
                    ApiErrorCodes.ACTIVE_RUN_LIMIT_EXCEEDED,
                    HttpStatus.TOO_MANY_REQUESTS,
                    "当前活跃任务数量已达上限（" + maxActive + "）");
        }

        // 3. 事务内写 run 与用户输入消息。
        String runId = UUID.randomUUID().toString();
        String messageId = UUID.randomUUID().toString();
        int maxAttempts = Math.max(1, properties.getMaxAttempts());
        AgentRunRecord run = new AgentRunRecord(
                runId,
                session,
                owner,
                RunStatus.QUEUED,
                messageId,
                null,
                null,
                null,
                0,
                maxAttempts,
                null,
                null,
                false,
                key,
                safeTraceId,
                null,
                now,
                null,
                null,
                now);
        ConversationMessage inputMessage = new ConversationMessage(
                messageId,
                session,
                runId,
                owner,
                "USER",
                effectiveInput,
                "text",
                metadataJson,
                now);
        try {
            transactionTemplate.executeWithoutResult(status -> {
                messageStore.save(inputMessage);
                runStore.insert(run);
            });
        } catch (RuntimeException e) {
            // 并发创建触发唯一约束：回查幂等键或会话活跃 run，映射为稳定业务错误。
            Optional<AgentRunRecord> conflict = runStore.findByIdempotencyKey(owner, key);
            if (conflict.isPresent()) {
                return resolveIdempotent(conflict.get(), session, effectiveInput, metadataJson);
            }
            Optional<AgentRunRecord> active = runStore.findActiveBySession(session);
            if (active.isPresent()) {
                throw new ApiException(
                        ApiErrorCodes.RUN_ALREADY_ACTIVE,
                        HttpStatus.CONFLICT,
                        "当前会话已有运行中的任务",
                        Map.of("activeRunId", active.get().runId()));
            }
            if (e instanceof DataAccessException conflictError) {
                throw new IllegalStateException("创建 run 失败", conflictError);
            }
            throw e;
        }
        metrics.runCreated();

        // 4. 事务提交后投递命令；失败时收敛为 FAILED / ENQUEUE_FAILED 并返回 503，避免 QUEUED 悬挂。
        try {
            queue.enqueue(RunCommand.start(runId, session, safeTraceId));
        } catch (RunQueueUnavailableException e) {
            markEnqueueFailed(runId);
            metrics.kafkaProduceFailed();
            throw new ApiException(
                    ApiErrorCodes.RUNTIME_UNAVAILABLE,
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "任务队列暂不可用，请稍后重试");
        }
        log.info("[run] 已创建并入队：runId={}，sessionId={}，idempotencyKey={}，inputChars={}，attachments={}，"
                        + "confirmations={}，requestTools={}，externalExecutions={}",
                runId, session, key, effectiveInput.length(), attachments.size(), decisions.size(),
                tools.size(), externalResults.size());
        return new CreateOutcome(run, true);
    }

    /**
     * 查询当前用户可见的 run。
     *
     * @param runId  run 标识
     * @param userId 当前用户标识
     * @return run 记录
     * @throws ApiException 不存在或非本人时 {@code 404 RUN_NOT_FOUND}
     */
    public AgentRunRecord getRun(String runId, String userId) {
        AgentRunRecord run = runStore.findById(runId)
                .orElseThrow(ChatRunService::runNotFound);
        if (!run.userId().equals(userId)) {
            throw runNotFound();
        }
        return run;
    }

    /**
     * 显式取消 run（幂等）。
     *
     * @param runId  run 标识
     * @param userId 当前用户标识
     * @return 取消结果；{@code accepted=true} 表示 RUNNING 已写入取消标记待 Worker 收敛（202）
     * @throws ApiException 不存在或非本人时 404
     */
    public CancelOutcome cancelRun(String runId, String userId) {
        AgentRunRecord run = getRun(runId, userId);
        for (int i = 0; i < 3; i++) {
            if (run.status().isTerminal()) {
                return new CancelOutcome(run, false);
            }
            long now = clock.millis();
            if (run.status() == RunStatus.QUEUED) {
                if (runStore.cancelQueued(runId, now)) {
                    metrics.runCancelled();
                    appendEventQuietly(RunEvent.cancelled(runId, "用户取消"));
                    log.info("[run] 排队中的 run 已直接取消：runId={}", runId);
                    AgentRunRecord cancelled = runStore.findById(runId).orElse(run);
                    return new CancelOutcome(cancelled, false);
                }
            } else if (run.status() == RunStatus.RUNNING) {
                boolean touched = runStore.requestCancel(runId, now);
                AgentRunRecord latest = runStore.findById(runId).orElse(run);
                if (latest.status().isTerminal()) {
                    return new CancelOutcome(latest, false);
                }
                if (latest.status() == RunStatus.RUNNING) {
                    if (touched) {
                        log.info("[run] 已写入取消标记，等待 Worker 收敛：runId={}", runId);
                    }
                    return new CancelOutcome(latest, true);
                }
                run = latest;
                continue;
            }
            // CAS 未命中：状态已被并发推进，重新读取后再判断。
            run = runStore.findById(runId).orElseThrow(ChatRunService::runNotFound);
        }
        return new CancelOutcome(run, run.status() == RunStatus.RUNNING);
    }

    /**
     * 分页查询会话历史消息（按时间倒序，游标翻页）。
     *
     * @param userId    当前用户标识
     * @param sessionId 会话标识
     * @param before    游标（{@code {createdAt}:{messageId}}），为空表示查询最新一页
     * @param limit     单页条数（1..100，默认 20）
     * @return 历史消息分页结果
     * @throws ApiException 会话不存在或非本人时 404
     */
    public MessagePage listMessages(String userId, String sessionId, String before, int limit) {
        requireKey(userId, "userId");
        requireKey(sessionId, "sessionId");
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit 必须在 1..100 之间");
        }
        if (!runStore.existsBySessionAndUser(sessionId, userId)) {
            throw new ApiException(
                    ApiErrorCodes.NOT_FOUND, HttpStatus.NOT_FOUND, "会话不存在或无权访问");
        }
        MessageCursor cursor = before == null || before.isBlank() ? null : MessageCursor.parse(before);
        int fetch = limit + 1;
        List<ConversationMessage> rows = cursor == null
                ? messageStore.listBySession(sessionId, null, null, fetch)
                : messageStore.listBySession(
                        sessionId, cursor.createdAt(), cursor.messageId(), fetch);
        boolean hasMore = rows.size() > limit;
        List<ConversationMessage> items = hasMore
                ? new ArrayList<>(rows.subList(0, limit))
                : new ArrayList<>(rows);
        String nextBefore = null;
        if (hasMore && !items.isEmpty()) {
            ConversationMessage last = items.get(items.size() - 1);
            nextBefore = new MessageCursor(last.createdAt(), last.messageId()).format();
        }
        return new MessagePage(List.copyOf(items), nextBefore);
    }

    /**
     * 查询会话中等待人工确认的工具调用（页面刷新后还原确认卡片）。
     *
     * @param userId    当前用户标识
     * @param sessionId 会话标识
     * @return 待确认工具调用；无待确认时返回空列表
     * @throws ApiException 会话不存在或非本人时 404
     */
    public List<AgentPendingToolCall> listPendingConfirmations(String userId, String sessionId) {
        requireKey(userId, "userId");
        requireKey(sessionId, "sessionId");
        if (!runStore.existsBySessionAndUser(sessionId, userId)) {
            throw new ApiException(
                    ApiErrorCodes.NOT_FOUND, HttpStatus.NOT_FOUND, "会话不存在或无权访问");
        }
        if (pendingConfirmationService == null) {
            return List.of();
        }
        return pendingConfirmationService.find(userId, sessionId);
    }

    /**
     * 查询会话中等待外部执行的工具调用（页面刷新后还原卡片）。
     *
     * @param userId    当前用户标识
     * @param sessionId 会话标识
     * @return 待外部执行响应
     * @throws ApiException 会话不存在或非本人时 404
     */
    public PendingExternalExecutionsResponse listPendingExternalExecutions(
            String userId, String sessionId) {
        requireKey(userId, "userId");
        requireKey(sessionId, "sessionId");
        if (!runStore.existsBySessionAndUser(sessionId, userId)) {
            throw new ApiException(
                    ApiErrorCodes.NOT_FOUND, HttpStatus.NOT_FOUND, "会话不存在或无权访问");
        }
        if (pendingExternalExecutionService == null) {
            return new PendingExternalExecutionsResponse(sessionId, null, List.of());
        }
        PendingExternalExecutionService.Snapshot snapshot =
                pendingExternalExecutionService.pending(userId, sessionId);
        List<AgentPendingToolCall> pending = snapshot.calls().stream()
                .map(block -> new AgentPendingToolCall(
                        block.getId(), block.getName(), inputJsonOf(block)))
                .toList();
        return new PendingExternalExecutionsResponse(sessionId, snapshot.replyId(), pending);
    }

    /** 序列化工具入参为 JSON 字符串；失败时退化为文本。 */
    private static String inputJsonOf(io.agentscope.core.message.ToolUseBlock block) {
        Object input = block.getInput();
        if (input == null || (input instanceof java.util.Map<?, ?> map && map.isEmpty())) {
            return block.getContent() == null ? "" : block.getContent();
        }
        try {
            return MAPPER.writeValueAsString(input);
        } catch (Exception e) {
            return String.valueOf(input);
        }
    }

    /** 校验请求级工具定义：数量上限、名称格式与唯一性。 */
    private static List<AgentRequestTool> requireRequestTools(List<AgentRequestTool> requestTools) {
        if (requestTools == null || requestTools.isEmpty()) {
            return List.of();
        }
        if (requestTools.size() > MAX_REQUEST_TOOLS) {
            throw new IllegalArgumentException("请求级工具数量不能超过 " + MAX_REQUEST_TOOLS);
        }
        Set<String> seen = new HashSet<>();
        for (AgentRequestTool tool : requestTools) {
            if (tool == null) {
                throw new IllegalArgumentException("请求级工具定义不能为空");
            }
            if (!tool.name().matches("[A-Za-z][A-Za-z0-9_-]{0,63}")) {
                throw new IllegalArgumentException(
                        "请求级工具名称不合法：" + tool.name() + "（仅支持字母开头，长度 1~64，可含数字/_/-）");
            }
            if (!seen.add(tool.name())) {
                throw new IllegalArgumentException("重复的请求级工具名称：" + tool.name());
            }
            if (tool.description().length() > 500) {
                throw new IllegalArgumentException("请求级工具描述不能超过 500 字符：" + tool.name());
            }
        }
        return List.copyOf(requestTools);
    }

    /** 校验外部执行结果：数量上限、标识唯一与输出长度。 */
    private static List<AgentExternalExecutionResult> requireExternalExecutions(
            List<AgentExternalExecutionResult> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        if (results.size() > MAX_EXTERNAL_EXECUTIONS) {
            throw new IllegalArgumentException("外部执行结果数量不能超过 " + MAX_EXTERNAL_EXECUTIONS);
        }
        Set<String> seen = new HashSet<>();
        for (AgentExternalExecutionResult result : results) {
            if (result == null) {
                throw new IllegalArgumentException("外部执行结果不能为空");
            }
            if (!seen.add(result.toolCallId())) {
                throw new IllegalArgumentException("重复的外部执行结果：" + result.toolCallId());
            }
            if (result.output().length() > MAX_EXTERNAL_OUTPUT_CHARS) {
                throw new IllegalArgumentException(
                        "外部执行结果输出不能超过 " + MAX_EXTERNAL_OUTPUT_CHARS + " 字符");
            }
        }
        return List.copyOf(results);
    }

    /** 校验确认决定：数量上限、标识唯一与拒绝原因长度。 */
    private static List<AgentConfirmation> requireConfirmations(List<AgentConfirmation> confirmations) {
        if (confirmations == null || confirmations.isEmpty()) {
            return List.of();
        }
        if (confirmations.size() > MAX_CONFIRMATIONS) {
            throw new IllegalArgumentException("确认决定数量不能超过 " + MAX_CONFIRMATIONS);
        }
        Set<String> seen = new HashSet<>();
        for (AgentConfirmation confirmation : confirmations) {
            if (confirmation == null) {
                throw new IllegalArgumentException("确认决定不能为空");
            }
            if (!seen.add(confirmation.toolCallId())) {
                throw new IllegalArgumentException("重复的工具调用确认：" + confirmation.toolCallId());
            }
            String reason = confirmation.reason();
            if (reason != null && reason.length() > MAX_CONFIRMATION_REASON_LENGTH) {
                throw new IllegalArgumentException(
                        "拒绝原因长度不能超过 " + MAX_CONFIRMATION_REASON_LENGTH + " 字符");
            }
        }
        return List.copyOf(confirmations);
    }

    /** 校验附件：归属、数量上限与存在性；未装配附件服务时拒绝带附件请求。 */
    private List<AttachmentRef> resolveAttachments(String userId, List<String> attachmentIds) {        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return List.of();
        }
        if (attachmentService == null) {
            throw new IllegalArgumentException("附件功能不可用（未装配 AttachmentService）");
        }
        return attachmentService.requireOwned(userId, attachmentIds);
    }

    /** 幂等键为空时生成服务端幂等键，并校验长度。 */
    private String resolveIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return UUID.randomUUID().toString();
        }
        String key = raw.trim();
        if (key.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "idempotencyKey 长度不能超过 " + MAX_IDEMPOTENCY_KEY_LENGTH);
        }
        return key;
    }

    /** 校验并规范化用户/会话标识。 */
    private static String requireKey(String raw, String name) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        String value = raw.trim();
        if (value.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException(name + " 长度不能超过 " + MAX_KEY_LENGTH);
        }
        return value;
    }

    /** 幂等命中：请求一致返回已有 run，否则抛出 409。 */
    private CreateOutcome resolveIdempotent(
            AgentRunRecord existing, String sessionId, String input, String metadataJson) {
        boolean sameSession = existing.sessionId().equals(sessionId);
        boolean sameInput = false;
        if (sameSession && existing.inputMessageId() != null) {
            Optional<ConversationMessage> message = messageStore.findById(existing.inputMessageId());
            sameInput = message.isPresent()
                    && Objects.equals(message.get().content(), input)
                    && Objects.equals(message.get().metadataJson(), metadataJson);
        }
        if (sameSession && sameInput) {
            return new CreateOutcome(existing, false);
        }
        throw new ApiException(
                ApiErrorCodes.IDEMPOTENCY_CONFLICT,
                HttpStatus.CONFLICT,
                "幂等键已用于不同的创建请求");
    }

    /** 入队失败时把 QUEUED run 收敛为 FAILED / ENQUEUE_FAILED，并尽力写失败事件。 */
    private void markEnqueueFailed(String runId) {
        long now = clock.millis();
        boolean failed;
        try {
            failed = runStore.failQueued(runId, ENQUEUE_FAILED, "任务入队失败", now);
        } catch (RuntimeException e) {
            log.error("[run] 入队失败后写入 FAILED 终态失败：runId={}，error={}",
                    runId, e.getClass().getSimpleName());
            return;
        }
        if (failed) {
            metrics.runFailed();
            appendEventQuietly(RunEvent.failed(runId, ENQUEUE_FAILED, "任务入队失败"));
            log.warn("[run] 任务入队失败，已标记 FAILED：runId={}，code={}", runId, ENQUEUE_FAILED);
        }
    }

    /** 终态事件写入失败不影响主流程（SSE 可通过数据库终态兜底补齐）。 */
    private void appendEventQuietly(RunEvent event) {
        try {
            eventLog.append(event);
        } catch (RuntimeException e) {
            log.warn("[run] 终态事件写入失败，将由 SSE 数据库兜底：runId={}，type={}，error={}",
                    event.runId(), event.type(), e.getClass().getSimpleName());
        }
    }

    private static ApiException runNotFound() {
        return new ApiException(ApiErrorCodes.RUN_NOT_FOUND, HttpStatus.NOT_FOUND, "任务不存在");
    }

    /**
     * 创建结果。
     *
     * @param run     run 记录
     * @param created 是否新建（{@code false} 表示幂等命中）
     */
    public record CreateOutcome(AgentRunRecord run, boolean created) {
    }

    /**
     * 取消结果。
     *
     * @param run      run 记录（最新状态）
     * @param accepted 是否已受理且等待 Worker 收敛（RUNNING 返回 202）
     */
    public record CancelOutcome(AgentRunRecord run, boolean accepted) {
    }

    /**
     * 历史消息分页结果。
     *
     * @param items      当前页消息（按创建时间倒序）
     * @param nextBefore 下一页游标；没有更早消息时为 {@code null}
     */
    public record MessagePage(List<ConversationMessage> items, String nextBefore) {
    }
}
