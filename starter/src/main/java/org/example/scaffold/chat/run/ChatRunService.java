package org.example.scaffold.chat.run;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventLog;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.chat.queue.RunQueue;
import org.example.scaffold.chat.queue.RunQueueUnavailableException;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.persistence.message.ConversationMessage;
import org.example.scaffold.persistence.message.ConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.properties.RunProperties;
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

    /** 入队失败时的稳定错误码。 */
    private static final String ENQUEUE_FAILED = "ENQUEUE_FAILED";

    private final AgentRunStore runStore;
    private final ConversationMessageStore messageStore;
    private final RunQueue queue;
    private final RunEventLog eventLog;
    private final RunProperties properties;
    private final RunMetrics metrics;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final Map<String, Deque<Long>> createTimestamps = new ConcurrentHashMap<>();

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
                transactionManager, Clock.systemUTC());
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
        String owner = requireKey(userId, "userId");
        String session = requireKey(sessionId, "sessionId");
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("输入内容不能为空");
        }
        if (input.length() > properties.getMaxInputChars()) {
            throw new IllegalArgumentException(
                    "输入内容超过长度上限 " + properties.getMaxInputChars() + " 字符");
        }
        String key = resolveIdempotencyKey(idempotencyKey);
        String safeTraceId = traceId == null || traceId.isBlank() ? null : traceId.trim();
        if (safeTraceId != null && safeTraceId.length() > 64) {
            safeTraceId = safeTraceId.substring(0, 64);
        }

        // 1. 幂等重放：同一用户同一幂等键且请求一致时直接返回已有 run（不占用限流配额）。
        Optional<AgentRunRecord> existing = runStore.findByIdempotencyKey(owner, key);
        if (existing.isPresent()) {
            return resolveIdempotent(existing.get(), session, input);
        }

        // 2. 限流与活跃数校验。
        long now = clock.millis();
        checkCreateRateLimit(owner, now);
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
                input,
                "text",
                null,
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
                return resolveIdempotent(conflict.get(), session, input);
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
        recordCreation(owner, now);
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
        log.info("[run] 已创建并入队：runId={}，sessionId={}，idempotencyKey={}，inputChars={}",
                runId, session, key, input.length());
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
            AgentRunRecord existing, String sessionId, String input) {
        boolean sameSession = existing.sessionId().equals(sessionId);
        boolean sameInput = false;
        if (sameSession && existing.inputMessageId() != null) {
            Optional<ConversationMessage> message = messageStore.findById(existing.inputMessageId());
            sameInput = message.isPresent() && Objects.equals(message.get().content(), input);
        }
        if (sameSession && sameInput) {
            return new CreateOutcome(existing, false);
        }
        throw new ApiException(
                ApiErrorCodes.IDEMPOTENCY_CONFLICT,
                HttpStatus.CONFLICT,
                "幂等键已用于不同的创建请求");
    }

    private void checkCreateRateLimit(String userId, long now) {
        Deque<Long> timestamps = createTimestamps.computeIfAbsent(userId, key -> new ArrayDeque<>());
        int limit = Math.max(1, properties.getCreateRateLimitPerMinute());
        synchronized (timestamps) {
            evictExpired(timestamps, now);
            if (timestamps.size() >= limit) {
                throw new ApiException(
                        ApiErrorCodes.RATE_LIMITED,
                        HttpStatus.TOO_MANY_REQUESTS,
                        "创建任务过于频繁，请稍后重试");
            }
        }
    }

    private void recordCreation(String userId, long now) {
        Deque<Long> timestamps = createTimestamps.computeIfAbsent(userId, key -> new ArrayDeque<>());
        synchronized (timestamps) {
            evictExpired(timestamps, now);
            timestamps.addLast(now);
        }
    }

    private static void evictExpired(Deque<Long> timestamps, long now) {
        long cutoff = now - RATE_LIMIT_WINDOW_MS;
        while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
            timestamps.removeFirst();
        }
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
