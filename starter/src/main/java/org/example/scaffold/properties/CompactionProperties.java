package org.example.scaffold.properties;

import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 上下文压缩配置，绑定 {@code demo.agent.compaction.*}。
 *
 * <p>默认值与原硬编码保持一致（触发 30 条、保留 10 条、参数截断 2000 字符），
 * 业务方可在不修改代码的前提下按消息规模调整。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.agent.compaction")
public class CompactionProperties {

    /** 上下文消息数达到该阈值时触发压缩。 */
    @Min(1)
    private int triggerMessages = 30;

    /** 压缩后保留的最近消息条数（原文不进入摘要）。 */
    @Min(0)
    private int keepMessages = 10;

    /** 压缩前对超长工具参数做非 LLM 截断的最大字符数，0 表示不截断。 */
    @Min(0)
    private int truncateArgLength = 2000;

    /** 可选的 token 触发阈值，0 表示仅按消息数触发。 */
    @Min(0)
    private int triggerTokens = 0;

    /** 压缩前是否把待压缩事实写入每日记忆日志。 */
    private boolean flushBeforeCompact = true;

    /** 压缩前是否把原始消息追加到未压缩日志文件，便于回溯。 */
    private boolean offloadBeforeCompact = true;

    /** 压缩摘要的最大保留字符数（治理阶段清洗/回退使用）。 */
    @Min(1)
    private int summaryMaxChars = 4000;
}
