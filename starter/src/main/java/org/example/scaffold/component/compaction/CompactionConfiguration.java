package org.example.scaffold.component.compaction;

import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.CompactionProperties;
import org.springframework.stereotype.Component;

/**
 * 压缩配置工厂：把 {@link CompactionProperties} 转换为 AgentScope 的 {@link CompactionConfig}。
 *
 * <p>所有阈值均来自 {@code demo.agent.compaction.*}，默认保持原有 30/10/2000 的行为；
 * 摘要提示词从 classpath {@code prompts/compaction-summary.txt} 读取，避免硬编码在 Java 类中。
 */
@Slf4j
@Component
public class CompactionConfiguration {

    private static final String SUMMARY_PROMPT_RESOURCE = "prompts/compaction-summary.txt";

    private final CompactionProperties properties;
    private final String summaryPrompt;

    public CompactionConfiguration(CompactionProperties properties) {
        this.properties = properties;
        this.summaryPrompt = loadSummaryPrompt();
    }

    /**
     * 构建上下文压缩配置。
     *
     * @return CompactionConfig
     */
    public CompactionConfig compactionConfig() {
        CompactionConfig.Builder builder = CompactionConfig.builder()
                .triggerMessages(properties.getTriggerMessages())
                .keepMessages(properties.getKeepMessages())
                .flushBeforeCompact(properties.isFlushBeforeCompact())
                .offloadBeforeCompact(properties.isOffloadBeforeCompact());
        if (properties.getTriggerTokens() > 0) {
            builder.triggerTokens(properties.getTriggerTokens());
        }
        if (properties.getTruncateArgLength() > 0) {
            builder.truncateArgs(CompactionConfig.TruncateArgsConfig.builder()
                    .maxArgLength(properties.getTruncateArgLength())
                    .truncationText("... [已截断] ...")
                    .build());
        }
        if (!summaryPrompt.isBlank()) {
            builder.summaryPrompt(summaryPrompt);
        }
        return builder.build();
    }

    /** 超大工具结果落盘配置，保持 SDK 默认策略。 */
    public ToolResultEvictionConfig toolResultEvictionConfig() {
        return ToolResultEvictionConfig.defaults();
    }

    /** 获取压缩摘要提示词（用于测试与诊断，不包含业务敏感信息）。 */
    public String summaryPrompt() {
        return summaryPrompt;
    }

    private static String loadSummaryPrompt() {
        try (InputStream in = CompactionConfiguration.class
                .getClassLoader()
                .getResourceAsStream(SUMMARY_PROMPT_RESOURCE)) {
            if (in == null) {
                log.warn("[compaction] 未找到摘要提示词资源 {}，使用 SDK 默认提示词", SUMMARY_PROMPT_RESOURCE);
                return "";
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            log.warn("[compaction] 读取摘要提示词失败，使用 SDK 默认提示词：{}", e.getMessage());
            return "";
        }
    }
}
