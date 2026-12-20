package org.example.scaffold.component.resilience;

import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.harness.agent.HarnessAgent;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.ResilienceProperties;
import org.example.scaffold.runtime.contract.AgentBuilderExtension;
import org.springframework.stereotype.Component;

/**
 * 运行时韧性 Extension：为每次新建的 Agent 配置模型/工具超时、重试与待处理工具恢复。
 *
 * <p>配置项来自 {@code demo.agent.resilience.*}；当 {@code enabled=false} 时不覆盖 SDK 默认值。
 * 这里是调用级保护，与 Worker 的 run 级重试分开。
 */
@Slf4j
@Component
public class RuntimeResilienceConfiguration implements AgentBuilderExtension {

    private final ResilienceProperties properties;

    public RuntimeResilienceConfiguration(ResilienceProperties properties) {
        this.properties = properties;
    }

    @Override
    public void extend(HarnessAgent.Builder builder) {
        if (!properties.isEnabled()) {
            log.info("[resilience] 韧性配置已关闭，使用 AgentScope 默认执行配置");
            return;
        }
        ExecutionConfig modelConfig = ExecutionConfig.builder()
                .timeout(properties.getModelTimeout())
                .maxAttempts(properties.getModelMaxAttempts())
                .retryOn(ExecutionConfig.RETRYABLE_ERRORS)
                .build();
        ExecutionConfig toolConfig = ExecutionConfig.builder()
                .timeout(properties.getToolTimeout())
                .maxAttempts(properties.getToolMaxAttempts())
                .retryOn(ExecutionConfig.RETRYABLE_ERRORS)
                .build();
        builder.modelExecutionConfig(modelConfig)
                .toolExecutionConfig(toolConfig)
                .enablePendingToolRecovery(properties.isPendingToolRecovery());
        log.debug("[resilience] 已应用韧性配置：modelTimeout={}，modelMaxAttempts={}，toolTimeout={}，"
                        + "toolMaxAttempts={}，pendingToolRecovery={}",
                properties.getModelTimeout(),
                properties.getModelMaxAttempts(),
                properties.getToolTimeout(),
                properties.getToolMaxAttempts(),
                properties.isPendingToolRecovery());
    }
}
