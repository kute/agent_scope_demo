package org.example.scaffold.model.runtime;

import io.agentscope.core.model.Model;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.model.provider.ModelProvider;
import org.example.scaffold.properties.ModelFallbackProperties;

/**
 * 备用模型持有者：启动时校验配置并构建一次，供 Agent Builder 扩展读取。
 *
 * <p>配置未启用时返回空；启用但缺少必要字段或厂商校验失败时启动快速失败。
 */
@Slf4j
public class FallbackModelHolder {

    private final Model model;

    /**
     * 创建备用模型持有者。
     *
     * @param properties 备用模型配置
     * @param modelProvider 模型客户端工厂
     */
    public FallbackModelHolder(ModelFallbackProperties properties, ModelProvider modelProvider) {
        if (properties == null || !properties.isEnabled()) {
            this.model = null;
            return;
        }
        if (!properties.isConfigured()) {
            throw new IllegalStateException(
                    "已启用模型回退但缺少 demo.model.fallback.provider / model-name 配置");
        }
        modelProvider.validate(
                properties.getProvider(), properties.getModelName(), properties.getBaseUrl());
        this.model = modelProvider.create(
                properties.getProvider(),
                properties.getModelName(),
                properties.getBaseUrl(),
                properties.isStream(),
                properties.getApiKey());
        log.info("[model] 备用模型初始化完成：provider={}，model={}，maxRetries={}",
                properties.getProvider(), properties.getModelName(), properties.getMaxRetries());
    }

    /** 是否已配置可用备用模型。 */
    public boolean isConfigured() {
        return model != null;
    }

    /** 备用模型实例；未配置时为 {@code null}。 */
    public Model model() {
        return model;
    }
}
