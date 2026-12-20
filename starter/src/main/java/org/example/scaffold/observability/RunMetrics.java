package org.example.scaffold.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;

/**
 * 异步 run 执行链路指标门面：封装 Micrometer Counter / Timer / Gauge，缺少 {@link MeterRegistry} 时安全降级为空操作。
 *
 * <p>指标清单：
 * <ul>
 *   <li>{@code agent.run.created/completed/failed/cancelled}：run 生命周期计数；</li>
 *   <li>{@code agent.run.queue.duration}：创建到被 Worker 领取的排队耗时；</li>
 *   <li>{@code agent.run.execution.duration}：领取到终态的执行耗时；</li>
 *   <li>{@code agent.run.retry}：Reaper 重新投递/重试次数；</li>
 *   <li>{@code agent.run.reaper.recovered}：Reaper 回收（租约过期重入队或失败收敛）次数；</li>
 *   <li>{@code agent.kafka.produce.failures}：Kafka 生产失败次数；</li>
 *   <li>{@code agent.kafka.dlt}：转入死信 Topic 的命令数；</li>
 *   <li>{@code agent.run.queued.oldest.age}：最老 QUEUED run 的年龄（秒）；</li>
 *   <li>{@code agent.kafka.consumer.lag}：消费者滞后（条）。</li>
 * </ul>
 *
 * <p>所有方法对空注册表或无指标后端安全；日志由调用方输出，指标类不打印敏感内容。
 */
@Slf4j
public class RunMetrics {

    private static final String RUN_CREATED = "agent.run.created";
    private static final String RUN_COMPLETED = "agent.run.completed";
    private static final String RUN_FAILED = "agent.run.failed";
    private static final String RUN_CANCELLED = "agent.run.cancelled";
    private static final String RUN_RETRY = "agent.run.retry";
    private static final String RUN_REAPER_RECOVERED = "agent.run.reaper.recovered";
    private static final String RUN_QUEUE_DURATION = "agent.run.queue.duration";
    private static final String RUN_EXECUTION_DURATION = "agent.run.execution.duration";
    private static final String KAFKA_PRODUCE_FAILURES = "agent.kafka.produce.failures";
    private static final String KAFKA_DLT = "agent.kafka.dlt";
    private static final String QUEUED_OLDEST_AGE = "agent.run.queued.oldest.age";
    private static final String CONSUMER_LAG = "agent.kafka.consumer.lag";

    private final MeterRegistry registry;
    private final AtomicLong oldestQueuedAgeSeconds = new AtomicLong(0L);
    private final AtomicLong consumerLag = new AtomicLong(0L);

    /** 无指标后端时的空实现。 */
    public RunMetrics() {
        this(null);
    }

    /**
     * 使用指定注册表创建指标门面。
     *
     * @param registry 指标注册表，可为空
     */
    public RunMetrics(MeterRegistry registry) {
        this.registry = registry;
        if (registry != null) {
            registerGauges(registry);
        }
    }

    private void registerGauges(MeterRegistry target) {
        Gauge.builder(QUEUED_OLDEST_AGE, oldestQueuedAgeSeconds, AtomicLong::doubleValue)
                .description("最老 QUEUED run 的等待年龄（秒）")
                .register(target);
        Gauge.builder(CONSUMER_LAG, consumerLag, AtomicLong::doubleValue)
                .description("任务命令消费者滞后（条）")
                .register(target);
    }

    /** 新建 run。 */
    public void runCreated() {
        increment(RUN_CREATED);
    }

    /** run 正常完成。 */
    public void runCompleted() {
        increment(RUN_COMPLETED);
    }

    /** run 失败（含入队失败、租约耗尽、超时）。 */
    public void runFailed() {
        increment(RUN_FAILED);
    }

    /** run 被取消。 */
    public void runCancelled() {
        increment(RUN_CANCELLED);
    }

    /** Reaper 重试或重新投递一次。 */
    public void runRetry() {
        increment(RUN_RETRY);
    }

    /** Reaper 成功回收一个 run（过期重入队或过期失败收敛）。 */
    public void reaperRecovered() {
        increment(RUN_REAPER_RECOVERED);
    }

    /** Kafka 生产失败一次（入队或事件写入）。 */
    public void kafkaProduceFailed() {
        increment(KAFKA_PRODUCE_FAILURES);
    }

    /** 一条非法/无法处理的命令转入死信 Topic。 */
    public void kafkaDlt() {
        increment(KAFKA_DLT);
    }

    /**
     * 记录 run 排队耗时（创建到被 Worker 领取）。
     *
     * @param duration 耗时，空或负数忽略
     */
    public void recordQueueDuration(Duration duration) {
        recordTimer(RUN_QUEUE_DURATION, duration);
    }

    /**
     * 记录 run 执行耗时（领取到终态）。
     *
     * @param status   终态名称（tag=status）
     * @param duration 耗时
     */
    public void recordExecutionDuration(String status, Duration duration) {
        Duration safe = duration == null || duration.isNegative() ? Duration.ZERO : duration;
        if (registry == null) {
            return;
        }
        registry.timer(RUN_EXECUTION_DURATION, "status", safeTag(status))
                .record(safe.toNanos(), TimeUnit.NANOSECONDS);
    }

    /**
     * 更新最老 QUEUED run 的等待年龄（秒），由 Reaper 扫描时刷新。
     *
     * @param age 等待时长，负数按 0 处理
     */
    public void updateOldestQueuedAge(Duration age) {
        oldestQueuedAgeSeconds.set(age == null || age.isNegative() ? 0L : Math.max(0L, age.toSeconds()));
    }

    /**
     * 更新消费者滞后（条）。
     *
     * @param lag 滞后条数，负数按 0 处理
     */
    public void updateConsumerLag(long lag) {
        consumerLag.set(Math.max(0L, lag));
    }

    private void recordTimer(String name, Duration duration) {
        if (registry == null || duration == null || duration.isNegative()) {
            return;
        }
        Timer timer = registry.timer(name);
        timer.record(duration.toNanos(), TimeUnit.NANOSECONDS);
    }

    private void increment(String name) {
        if (registry == null) {
            return;
        }
        Counter counter = registry.counter(name);
        counter.increment();
    }

    private static String safeTag(String status) {
        return status == null || status.isBlank() ? "UNKNOWN" : status;
    }
}
