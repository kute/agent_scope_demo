package org.example.scaffold.model.config;

import org.example.scaffold.model.provider.ModelProvider;
import org.example.scaffold.model.runtime.FallbackModelHolder;
import org.example.scaffold.properties.ModelFallbackProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 模型回退配置装配：构建备用模型持有者。
 */
@Configuration
@EnableConfigurationProperties(ModelFallbackProperties.class)
public class ModelFallbackConfiguration {

    /**
     * 备用模型持有者；配置启用时在此完成校验与客户端创建。
     *
     * @param properties 备用模型配置
     * @param modelProvider 模型客户端工厂
     * @return FallbackModelHolder
     */
    @Bean
    public FallbackModelHolder fallbackModelHolder(
            ModelFallbackProperties properties, ModelProvider modelProvider) {
        return new FallbackModelHolder(properties, modelProvider);
    }
}
