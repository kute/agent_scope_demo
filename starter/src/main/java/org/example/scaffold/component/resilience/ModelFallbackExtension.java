package org.example.scaffold.component.resilience;

import io.agentscope.harness.agent.HarnessAgent;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.model.runtime.FallbackModelHolder;
import org.example.scaffold.observability.AgentMetrics;
import org.example.scaffold.properties.ModelFallbackProperties;
import org.example.scaffold.runtime.contract.AgentBuilderExtension;
import org.springframework.stereotype.Component;

/**
 * 模型回退 Builder 扩展：配置主模型失败后的最大重试次数、备用模型与切换监听。
 *
 * <p>采用官方 Builder 原生 fallbackModel / maxRetries / failoverListener 能力，
 * 不通过中间件重复包装模型调用；监听器只记录模型名、错误类型与指标。
 */
@Slf4j
@Component
public class ModelFallbackExtension implements AgentBuilderExtension {

    private final FallbackModelHolder holder;
    private final ModelFallbackProperties properties;
    private final AgentMetrics metrics;

    /**
     * 创建模型回退扩展。
     *
     * @param holder 备用模型持有者
     * @param properties 备用模型配置
     * @param metrics 指标门面
     */
    public ModelFallbackExtension(
            FallbackModelHolder holder,
            ModelFallbackProperties properties,
            AgentMetrics metrics) {
        this.holder = holder;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Override
    public void extend(HarnessAgent.Builder builder) {
        if (holder == null || !holder.isConfigured()) {
            return;
        }
        builder.maxRetries(Math.max(1, properties.getMaxRetries()))
                .fallbackModel(holder.model())
                .failoverListener((primary, error) -> {
                    String primaryName = primary == null ? "unknown" : primary.getModelName();
                    String errorType = error == null ? "unknown" : error.getClass().getSimpleName();
                    log.warn("[model] 主模型失败，已切换备用模型：primary={}，error={}",
                            primaryName, errorType);
                    metrics.recordModelFailover(primaryName, errorType);
                });
    }
}
