package org.example.scaffold.properties;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 运行时韧性配置，绑定 {@code demo.agent.resilience.*}。
 *
 * <p>模型/工具超时与重试属于“调用级”保护；run 级重试由 Worker/Reaper 负责，二者互不替代。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.agent.resilience")
public class ResilienceProperties {

    /** 总开关；关闭时不覆盖 SDK 默认执行配置。 */
    private boolean enabled = true;

    /** 单次模型调用超时时间，默认 90 秒。 */
    private Duration modelTimeout = Duration.ofSeconds(90);

    /** 模型调用最大尝试次数，默认 2。 */
    @Min(1)
    private int modelMaxAttempts = 2;

    /** 单次工具调用超时时间，默认 45 秒。 */
    private Duration toolTimeout = Duration.ofSeconds(45);

    /** 工具调用最大尝试次数，默认 1（有副作用的工具不应盲目重试）。 */
    @Min(1)
    private int toolMaxAttempts = 1;

    /** 是否启用待处理工具恢复，默认开启。 */
    private boolean pendingToolRecovery = true;

    /** 剩余迭代次数不大于该阈值时注入提醒；0 表示关闭。 */
    @Min(0)
    private int iterationBudgetWarnRemaining = 5;

    /** 轮次预算提醒文案；使用通用中文，不包含业务术语。 */
    @NotBlank
    private String iterationBudgetReminder =
            "提醒：当前任务的剩余执行轮次不多。请优先完成最关键的步骤，必要时先给出阶段性结论，避免无意义的重复调用。";
}
