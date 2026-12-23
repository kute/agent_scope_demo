package org.example.scaffold.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.util.concurrent.TimeUnit;

/**
 * Agent 指标门面：封装 Micrometer Timer 记录，缺少 {@link MeterRegistry} 时安全降级为空操作。
 *
 * <p>指标名：
 * <ul>
 *   <li>{@code agent.model.duration}：模型调用耗时（tag: model、status）；</li>
 *   <li>{@code agent.model.ttft}：模型首 token 延迟（tag: model）；</li>
 *   <li>{@code agent.run.duration}：run 执行耗时（tag: status）。</li>
 * </ul>
 */
public class AgentMetrics {

    private static final String MODEL_DURATION = "agent.model.duration";
    private static final String MODEL_TTFT = "agent.model.ttft";
    private static final String MODEL_FAILOVER = "agent.model.failover";
    private static final String RUN_DURATION = "agent.run.duration";

    private final MeterRegistry registry;

    /** 无指标后端时的空实现。 */
    public AgentMetrics() {
        this(null);
    }

    /**
     * 使用指定 MeterRegistry 创建指标门面。
     *
     * @param registry 指标注册表，可为空
     */
    public AgentMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /**
     * 记录模型调用耗时与首 token 延迟。
     *
     * @param model           模型名
     * @param status          调用状态（SUCCESS/ERROR/CANCELLED）
     * @param durationNanos   总耗时（纳秒）
     * @param firstTokenNanos 首 token 耗时（纳秒），未收到首 token 时传负数
     */
    public void recordModelCall(String model, String status, long durationNanos, long firstTokenNanos) {
        if (registry == null) {
            return;
        }
        String safeModel = model == null || model.isBlank() ? "unknown" : model;
        String safeStatus = status == null || status.isBlank() ? "UNKNOWN" : status;
        registry.timer(MODEL_DURATION, Tags.of("model", safeModel, "status", safeStatus))
                .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
        if (firstTokenNanos >= 0) {
            registry.timer(MODEL_TTFT, Tags.of("model", safeModel))
                    .record(firstTokenNanos, TimeUnit.NANOSECONDS);
        }
    }

    /**
     * 记录一次主模型失败切换备用模型的次数。
     *
     * @param primaryModel 失败的模型名
     * @param errorType 错误类型（仅类名）
     */
    public void recordModelFailover(String primaryModel, String errorType) {
        if (registry == null) {
            return;
        }
        String safeModel = primaryModel == null || primaryModel.isBlank() ? "unknown" : primaryModel;
        String safeError = errorType == null || errorType.isBlank() ? "unknown" : errorType;
        registry.counter(MODEL_FAILOVER, Tags.of("model", safeModel, "error", safeError)).increment();
    }

    /**
     * 记录 run 执行耗时。
     *
     * @param status        终态（COMPLETED/FAILED/CANCELLED 等）
     * @param durationNanos 耗时（纳秒）
     */
    public void recordRun(String status, long durationNanos) {
        if (registry == null) {
            return;
        }
        registry.timer(RUN_DURATION, Tags.of("status", status == null ? "UNKNOWN" : status))
                .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }
}
