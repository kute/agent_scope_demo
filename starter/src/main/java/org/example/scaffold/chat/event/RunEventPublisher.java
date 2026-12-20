package org.example.scaffold.chat.event;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.properties.RunProperties;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * 事件聚合与发布器：把连续同类型的 {@code thinking}/{@code content} 增量按时间窗口与字符阈值合并后写入事件日志。
 *
 * <p>规则：
 * <ul>
 *   <li>{@code thinking}/{@code content} 连续增量合并，达到字符阈值立即发送，否则等待窗口结束发送；</li>
 *   <li>其他类型事件（工具、终态等）先刷新待发送增量，再立即发送；遇到终态事件后结束发布流；</li>
 *   <li>写入事件日志失败时做有限次重试并记录指标；仍失败则跳过该事件以保证 run 继续执行，
 *       终态事件缺失由 SSE 的数据库终态兜底补齐；</li>
 *   <li>日志不输出增量正文。</li>
 * </ul>
 */
@Slf4j
public class RunEventPublisher {

    /** 单条事件写入的最大尝试次数（首次 + 2 次重试）。 */
    private static final int MAX_APPEND_ATTEMPTS = 3;

    private final RunEventLog eventLog;
    private final RunMetrics metrics;
    private final int maxDeltaChars;
    private final long coalesceWindowMs;
    private final Scheduler scheduler;

    /**
     * 创建发布器（默认使用 {@link Schedulers#parallel()} 与空指标门面）。
     *
     * @param eventLog   事件日志
     * @param properties run 配置
     */
    public RunEventPublisher(RunEventLog eventLog, RunProperties properties) {
        this(eventLog, properties, Schedulers.parallel(), new RunMetrics());
    }

    /**
     * 创建发布器（可注入调度器，便于测试）。
     *
     * @param eventLog   事件日志
     * @param properties run 配置
     * @param scheduler  定时刷新调度器
     */
    public RunEventPublisher(RunEventLog eventLog, RunProperties properties, Scheduler scheduler) {
        this(eventLog, properties, scheduler, new RunMetrics());
    }

    /**
     * 创建发布器。
     *
     * @param eventLog   事件日志
     * @param properties run 配置
     * @param scheduler  定时刷新调度器
     * @param metrics    运行指标门面，可为空
     */
    public RunEventPublisher(
            RunEventLog eventLog,
            RunProperties properties,
            Scheduler scheduler,
            RunMetrics metrics) {
        if (eventLog == null) {
            throw new IllegalArgumentException("事件日志不能为空");
        }
        if (properties == null) {
            throw new IllegalArgumentException("run 配置不能为空");
        }
        if (scheduler == null) {
            throw new IllegalArgumentException("调度器不能为空");
        }
        this.eventLog = eventLog;
        this.metrics = metrics == null ? new RunMetrics() : metrics;
        this.maxDeltaChars = Math.max(1, properties.getEventCoalesceMaxChars());
        this.coalesceWindowMs = Math.max(0L, properties.getEventCoalesceWindow().toMillis());
        this.scheduler = scheduler;
    }

    /**
     * 订阅事件流并聚合发布，返回实际写入事件日志的记录流。
     *
     * @param events 原始事件流
     * @return 已发布事件记录流（含坐标）
     */
    public Flux<RunEventRecord> publish(Flux<RunEvent> events) {
        Objects.requireNonNull(events, "事件流不能为空");
        return Flux.create(sink -> new PublishSession(sink).subscribe(events));
    }

    /** 单次订阅的聚合状态；所有状态访问在会话内部串行化。 */
    private final class PublishSession {

        private final FluxSink<RunEventRecord> sink;
        private final Scheduler.Worker worker;
        private final AtomicBoolean terminated = new AtomicBoolean(false);
        private Disposable upstream;
        private Disposable timer;
        private RunEventType pendingType;
        private String pendingRunId;
        private StringBuilder pendingDelta;

        private PublishSession(FluxSink<RunEventRecord> sink) {
            this.sink = sink;
            this.worker = scheduler.createWorker();
        }

        private void subscribe(Flux<RunEvent> events) {
            sink.onCancel(this::terminate);
            sink.onDispose(this::terminate);
            Disposable subscription = events.subscribe(this::onNext, this::onError, this::onComplete);
            this.upstream = subscription;
            if (terminated.get() && !subscription.isDisposed()) {
                subscription.dispose();
            }
        }

        private synchronized void onNext(RunEvent event) {
            if (terminated.get() || event == null) {
                return;
            }
            if (isDeltaType(event.type())) {
                String delta = event.delta();
                if (delta == null || delta.isEmpty()) {
                    return;
                }
                if (pendingType == event.type()
                        && Objects.equals(pendingRunId, event.runId())) {
                    pendingDelta.append(delta);
                } else {
                    flushPending();
                    pendingType = event.type();
                    pendingRunId = event.runId();
                    pendingDelta = new StringBuilder(delta);
                }
                if (pendingDelta.length() >= maxDeltaChars || coalesceWindowMs <= 0L) {
                    flushPending();
                } else {
                    rescheduleTimer();
                }
                return;
            }
            flushPending();
            emit(event);
        }

        private synchronized void onError(Throwable error) {
            if (!terminated.compareAndSet(false, true)) {
                return;
            }
            cancelTimer();
            pendingType = null;
            pendingRunId = null;
            pendingDelta = null;
            worker.dispose();
            log.warn("[event] 上游事件流异常：error={}", error.getClass().getSimpleName());
            sink.error(error);
        }

        private synchronized void onComplete() {
            if (terminated.get()) {
                return;
            }
            flushPending();
            finish();
        }

        private void rescheduleTimer() {
            cancelTimer();
            if (coalesceWindowMs <= 0L) {
                flushPending();
                return;
            }
            if (terminated.get()) {
                return;
            }
            timer = worker.schedule(this::flushTimer, coalesceWindowMs, TimeUnit.MILLISECONDS);
        }

        private synchronized void flushTimer() {
            if (!terminated.get()) {
                flushPending();
            }
        }

        private void flushPending() {
            if (pendingType == null) {
                return;
            }
            RunEventType type = pendingType;
            String runId = pendingRunId;
            String delta = pendingDelta == null ? "" : pendingDelta.toString();
            pendingType = null;
            pendingRunId = null;
            pendingDelta = null;
            cancelTimer();
            if (delta.isEmpty() || runId == null) {
                return;
            }
            RunEvent merged = type == RunEventType.THINKING
                    ? RunEvent.thinking(runId, delta)
                    : RunEvent.content(runId, delta);
            emit(merged);
        }

        private void emit(RunEvent event) {
            if (terminated.get()) {
                return;
            }
            RunEventRecord record = appendWithRetry(event);
            if (record != null) {
                sink.next(record);
            }
            if (event.isTerminal()) {
                finish();
            }
        }

        /** 有限次重试写入事件日志；最终失败时返回空并记录指标，不中断 run 执行。 */
        private RunEventRecord appendWithRetry(RunEvent event) {
            for (int attempt = 1; attempt <= MAX_APPEND_ATTEMPTS; attempt++) {
                try {
                    EventCoordinate coordinate = eventLog.append(event);
                    return new RunEventRecord(coordinate, event);
                } catch (RuntimeException e) {
                    metrics.kafkaProduceFailed();
                    if (attempt == MAX_APPEND_ATTEMPTS) {
                        log.error("[event] 事件写入重试耗尽，跳过该事件：runId={}，type={}，error={}",
                                event.runId(), event.type(), e.getClass().getSimpleName());
                        return null;
                    }
                    log.warn("[event] 事件写入失败，准备重试：runId={}，type={}，attempt={}，error={}",
                            event.runId(), event.type(), attempt, e.getClass().getSimpleName());
                }
            }
            return null;
        }

        private void finish() {
            if (!terminated.compareAndSet(false, true)) {
                return;
            }
            cancelTimer();
            pendingType = null;
            pendingRunId = null;
            pendingDelta = null;
            worker.dispose();
            Disposable currentUpstream = upstream;
            if (currentUpstream != null && !currentUpstream.isDisposed()) {
                currentUpstream.dispose();
            }
            sink.complete();
        }

        private void terminate() {
            if (!terminated.compareAndSet(false, true)) {
                return;
            }
            synchronized (this) {
                cancelTimer();
                pendingType = null;
                pendingRunId = null;
                pendingDelta = null;
                worker.dispose();
            }
            Disposable currentUpstream = upstream;
            if (currentUpstream != null && !currentUpstream.isDisposed()) {
                currentUpstream.dispose();
            }
        }

        private void cancelTimer() {
            if (timer != null) {
                timer.dispose();
                timer = null;
            }
        }

        private boolean isDeltaType(RunEventType type) {
            return type == RunEventType.THINKING || type == RunEventType.CONTENT;
        }
    }
}
