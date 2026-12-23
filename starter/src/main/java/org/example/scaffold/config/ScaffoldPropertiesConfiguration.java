package org.example.scaffold.config;

import org.example.scaffold.properties.ChannelProperties;
import org.example.scaffold.properties.FilesystemProperties;
import org.example.scaffold.properties.LongTermMemoryProperties;
import org.example.scaffold.properties.McpProperties;
import org.example.scaffold.properties.MiddlewareProperties;
import org.example.scaffold.properties.ModelBroadcastProperties;
import org.example.scaffold.properties.ModelFallbackProperties;
import org.example.scaffold.properties.RagProperties;
import org.example.scaffold.properties.SkillLearningProperties;
import org.example.scaffold.properties.SkillMarketProperties;
import org.example.scaffold.properties.ToolGroupProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 脚手架扩展配置统一注册入口。
 *
 * <p>集中启用各扩展模块的 {@code @ConfigurationProperties} 绑定，保证即使对应能力默认关闭，
 * 配置类也能被正确绑定、校验并被 IDE 元数据识别。
 */
@Configuration
@EnableConfigurationProperties({
        FilesystemProperties.class,
        ToolGroupProperties.class,
        MiddlewareProperties.class,
        McpProperties.class,
        RagProperties.class,
        LongTermMemoryProperties.class,
        SkillMarketProperties.class,
        SkillLearningProperties.class,
        ChannelProperties.class,
        ModelFallbackProperties.class,
        ModelBroadcastProperties.class
})
public class ScaffoldPropertiesConfiguration {
}
