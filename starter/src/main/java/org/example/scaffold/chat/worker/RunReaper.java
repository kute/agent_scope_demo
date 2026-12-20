package org.example.scaffold.chat.worker;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventLog;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.chat.queue.RunQueue;
import org.example.scaffold.chat.queue.RunQueueUnavailableException;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.properties.RunProperties;

/**
 * Reaper 对账器：定时扫描数据库，回收租约过期的 RUNNING run 并重发滞留 QUEUED run 的命令。
 *
 * <p>处理规则：
 * <ul>
 *   <li>{@code RUNNING} 且租约过期：{@code attempt < max_attempts} 时 CAS 回 {@code QUEUED} 并重新
 *       produce START 命令；否则 CAS 落 {@code FAILED / LEASE_EXPIRED_MAX_ATTEMPTS} 并尽力写终态事件；</li>
 *   <li>{@code QUEUED} 滞留超过 {@code demo.run.queued-stale-threshold}（覆盖 DB 提交后、produce 前
 *       进程崩溃的窗口）：先 CAS 刷新 {@code updated_at} 做节流，再重新 produce START 命令；</li>
 *   <li>重复命令由 Worker 消费端的 DB CAS 幂等忽略，因此 Reaper 可以安全重发；</li>
 *   <li>每次扫描刷新最老 QUEUED run 的等待年龄指标；日志只输出 runId/attempt 等低敏字段。</li>
 * </ul>
 */
@Slf4j
public class RunReaper implements AutoCloseable {

    /** 单次扫描每类记录的处理上限，避免长事务与大内存占用。 */
    private static final int BATCH_LIMIT = 100;

    private static final String LEASE_EXPIRED_CODE = "LEASE_EXPIRED_MAX_ATTEMPTS";
    private static final String LEASE_EXPIRED_MESSAGE = "任务执行租约过期且达到最大重试次数";

    private final AgentRunStore runStore;
    private final RunQueue queue;
    private final RunEventLog eventLog;
    private final RunProperties properties;
    private final RunMetrics metrics;
    private final Clock clock;
    private ScheduledExecutorService scheduler;

    /**
     * 创建 Reaper（使用系统时钟）。
     *
     * @param runStore   run 存储
     * @param queue      任务命令队列
     * @param eventLog   事件日志
     * @param properties run 配置
     * @param metrics    指标门面，可为空
     */
    public RunReaper(
            AgentRunStore runStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics metrics) {
        this(runStore, queue, eventLog, properties, metrics, Clock.systemUTC());
    }

    /**
     * 创建 Reaper（可注入时钟，便于测试）。
     *
     * @param runStore   run 存储
     * @param queue      任务命令队列
     * @param eventLog   事件日志
     * @param properties run 配置
     * @param metrics    指标门面，可为空
     * @param clock      时钟
     */
    public RunReaper(
            AgentRunStore runStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics metrics,
            Clock clock) {
        if (runStore == null || queue == null || eventLog == null
                || properties == null || clock == null) {
            throw new IllegalArgumentException("RunReaper 依赖不能为空");
        }
        this.runStore = runStore;
        this.queue = queue;
        this.eventLog = eventLog;
        this.properties = properties;
        this.metrics = metrics == null ? new RunMetrics() : metrics;
        this.clock = clock;
    }

    /** 启动定时对账循环（重复调用幂等）。 */
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        long intervalMs = Math.max(100L, properties.getReaperInterval().toMillis());
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "run-reaper");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(
                this::reapOnceSafely, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        this.scheduler = executor;
        log.info("[reaper] 定时对账已启动：intervalMs={}", intervalMs);
    }

    /** 停止定时对账循环（重复调用幂等）。 */
    public synchronized void stop() {
        ScheduledExecutorService current = scheduler;
        this.scheduler = null;
        if (current != null) {
            current.shutdownNow();
            log.info("[reaper] 定时对账已停止");
        }
    }

    /** 关闭定时对账循环。 */
    @Override
    public void close() {
        stop();
    }

    /** 定时调度入口：捕获所有异常，避免单次失败终止周期任务。 */
    private void reapOnceSafely() {
        try {
            reapOnce();
        } catch (RuntimeException e) {
            log.error("[reaper] 对账扫描失败：error={}", e.getClass().getSimpleName(), e);
        }
    }

    /**
     * 执行一次对账扫描（测试可直接调用，不依赖定时器）。
     */
    public void reapOnce() {
        long now = clock.millis();
        refreshOldestQueuedMetric(now);
        recoverExpiredRunning(now);
        resendStaleQueued(now);
    }

    private void refreshOldestQueuedMetric(long now) {
        try {
            Long oldest = runStore.findOldestQueuedCreatedAt();
            if (oldest == null) {
                metrics.updateOldestQueuedAge(Duration.ZERO);
            } else {
                metrics.updateOldestQueuedAge(Duration.ofMillis(Math.max(0L, now - oldest)));
            }
        } catch (RuntimeException e) {
            log.warn("[reaper] 刷新排队年龄指标失败：error={}", e.getClass().getSimpleName());
        }
    }

    private void recoverExpiredRunning(long now) {
        List<AgentRunRecord> expired;
        try {
            expired = runStore.findExpiredRunning(now, BATCH_LIMIT);
        } catch (RuntimeException e) {
            log.error("[reaper] 查询租约过期 run 失败：error={}", e.getClass().getSimpleName());
            return;
        }
        for (AgentRunRecord run : expired) {
            if (run.leaseOwner() == null) {
                continue;
            }
            if (run.attempt() < run.maxAttempts()) {
                requeueExpired(run, now);
            } else {
                failExpired(run, now);
            }
        }
    }

    private void requeueExpired(AgentRunRecord run, long now) {
        boolean requeued;
        try {
            requeued = runStore.requeueExpired(
                    run.runId(), run.leaseOwner(), run.attempt(), now);
        } catch (RuntimeException e) {
            log.warn("[reaper] 租约过期重入队失败：runId={}，error={}",
                    run.runId(), e.getClass().getSimpleName());
            return;
        }
        if (!requeued) {
            log.debug("[reaper] 租约回收 CAS 未命中（已被其他流程推进）：runId={}，attempt={}",
                    run.runId(), run.attempt());
            return;
        }
        metrics.runRetry();
        metrics.reaperRecovered();
        enqueueQuietly(run);
        log.warn("[reaper] 租约过期的 run 已重新入队：runId={}，sessionId={}，attempt={}，maxAttempts={}",
                run.runId(), run.sessionId(), run.attempt(), run.maxAttempts());
    }

    private void failExpired(AgentRunRecord run, long now) {
        boolean failed;
        try {
            failed = runStore.failExpired(
                    run.runId(),
                    run.leaseOwner(),
                    run.attempt(),
                    LEASE_EXPIRED_CODE,
                    LEASE_EXPIRED_MESSAGE,
                    now);
        } catch (RuntimeException e) {
            log.warn("[reaper] 租约过期落 FAILED 失败：runId={}，error={}",
                    run.runId(), e.getClass().getSimpleName());
            return;
        }
        if (!failed) {
            log.debug("[reaper] 租约过期失败收敛 CAS 未命中：runId={}，attempt={}",
                    run.runId(), run.attempt());
            return;
        }
        metrics.runFailed();
        metrics.reaperRecovered();
        appendEventQuietly(RunEvent.failed(run.runId(), LEASE_EXPIRED_CODE, LEASE_EXPIRED_MESSAGE));
        log.warn("[reaper] 租约过期且达到最大尝试次数，已标记 FAILED：runId={}，sessionId={}，attempt={}",
                run.runId(), run.sessionId(), run.attempt());
    }

    private void resendStaleQueued(long now) {
        long cutoff = now - Math.max(1L, properties.getQueuedStaleThreshold().toMillis());
        List<AgentRunRecord> stale;
        try {
            stale = runStore.findStaleQueued(cutoff, BATCH_LIMIT);
        } catch (RuntimeException e) {
            log.error("[reaper] 查询滞留 QUEUED run 失败：error={}", e.getClass().getSimpleName());
            return;
        }
        for (AgentRunRecord run : stale) {
            boolean touched;
            try {
                touched = runStore.touchQueued(run.runId(), now);
            } catch (RuntimeException e) {
                log.warn("[reaper] 刷新滞留 QUEUED 节流时间失败：runId={}，error={}",
                        run.runId(), e.getClass().getSimpleName());
                continue;
            }
            if (!touched) {
                continue;
            }
            metrics.runRetry();
            enqueueQuietly(run);
            log.warn("[reaper] 滞留 QUEUED run 已重发命令：runId={}，sessionId={}",
                    run.runId(), run.sessionId());
        }
    }

    private void enqueueQuietly(AgentRunRecord run) {
        try {
            queue.enqueue(RunCommand.start(run.runId(), run.sessionId(), run.traceId()));
        } catch (RunQueueUnavailableException e) {
            metrics.kafkaProduceFailed();
            log.warn("[reaper] 重发命令失败（等待下一轮对账）：runId={}，sessionId={}，error={}",
                    run.runId(), run.sessionId(), e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            metrics.kafkaProduceFailed();
            log.error("[reaper] 重发命令出现未预期异常：runId={}，error={}",
                    run.runId(), e.getClass().getSimpleName());
        }
    }

    private void appendEventQuietly(RunEvent event) {
        try {
            eventLog.append(event);
        } catch (RuntimeException e) {
            log.warn("[reaper] 终态事件写入失败，将由 SSE 数据库兜底：runId={}，type={}，error={}",
                    event.runId(), event.type(), e.getClass().getSimpleName());
        }
    }
}
